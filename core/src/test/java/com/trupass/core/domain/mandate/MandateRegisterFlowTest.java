package com.trupass.core.domain.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제 권한 등록: 로그인 → 패스키 등록 → 카드 등록 → 서명 준비 → 가짜 인증기로 서명 → POST /mandates. Google 검증만 가짜로 바꾸고 실제 DB ·
 * Redis · Mock PG · 로컬 파일 감사 보관소(임시 폴더)를 쓴다. 시계는 {@link ClockOverride#T0}(KST 2026-12-01 09:00)에
 * 고정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class MandateRegisterFlowTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Path AUDIT_DIR = tempDir();

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @DynamicPropertySource
  static void auditDir(DynamicPropertyRegistry registry) {
    registry.add("trupass.audit.local-dir", AUDIT_DIR::toString);
  }

  @Autowired MockMvc mockMvc;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redisTemplate;
  @Autowired StepUpTestSupport stepUp;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired WebAuthnVerifier webAuthnVerifier;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(ClockOverride.T0);
  }

  @Test
  void 서명하면_결제_권한이_등록되고_서명_원본이_감사_파일에_남고_카드가_묶인다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-ok");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    long passkeyId = stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_register_ok");

    String options = signingOptions(session, cardId);
    String signingRequestId = JsonPath.read(options, "$.result.signingRequestId");
    String signedPayload = JsonPath.read(options, "$.result.signedPayload");
    String credential = device.assertWith(options);

    String body =
        register(session, signingRequestId, credential)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("COMMON201"))
            .andExpect(jsonPath("$.result.holderName").value("여행자"))
            .andExpect(jsonPath("$.result.paymentMethod.paymentMethodId").value(cardId))
            .andExpect(jsonPath("$.result.paymentMethod.cardCompany").value("목업카드"))
            .andExpect(jsonPath("$.result.perPaymentLimit").value(300000))
            .andExpect(jsonPath("$.result.monthlyLimit").value(1000000))
            .andExpect(jsonPath("$.result.allowFlight").value(true))
            .andExpect(jsonPath("$.result.allowStay").value(true))
            .andExpect(jsonPath("$.result.allowExperience").value(false))
            .andExpect(jsonPath("$.result.termType").value("ONE_YEAR"))
            .andExpect(jsonPath("$.result.validFrom").value("2026-12-01"))
            .andExpect(jsonPath("$.result.validUntil").value("2027-11-30"))
            .andExpect(jsonPath("$.result.approvalMode").value("PASSKEY_EVERY_PAYMENT"))
            .andExpect(jsonPath("$.result.status").value("ACTIVE"))
            .andExpect(jsonPath("$.result.signedAt").value("2026-12-01T00:00:00Z"))
            .andExpect(jsonPath("$.result.revokedAt").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();
    long mandateId = ((Number) JsonPath.read(body, "$.result.mandateId")).longValue();
    assertThat(JsonPath.<String>read(body, "$.result.mandateNo"))
        .isEqualTo("TP-M-261201" + String.format("%02d", mandateId));

    // DB에는 서명 원문과 서명에 쓴 패스키가 남는다
    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT status, signed_payload, passkey_id, audit_location, audit_sha256,"
                + " signing_request_id FROM mandates WHERE id = ?",
            mandateId);
    assertThat(row.get("status")).isEqualTo("ACTIVE");
    assertThat(row.get("signed_payload")).isEqualTo(signedPayload);
    assertThat(((Number) row.get("passkey_id")).longValue()).isEqualTo(passkeyId);
    assertThat(row.get("signing_request_id")).isEqualTo(signingRequestId);

    // 감사 파일의 그 위치에 서명 원문과 서명 값이 있고, 해시가 DB와 맞는다
    String location = (String) row.get("audit_location");
    assertThat(location)
        .startsWith(AUDIT_DIR.resolve("mandates.jsonl").toAbsolutePath().toString());
    JsonNode audit = MAPPER.readTree(lineAt(location));
    byte[] payload = Base64.getDecoder().decode(audit.get("payload").asString());
    assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)))
        .isEqualTo(row.get("audit_sha256"));
    JsonNode record = MAPPER.readTree(new String(payload, StandardCharsets.UTF_8));
    assertThat(record.get("signedPayload").asString()).isEqualTo(signedPayload);
    assertThat(record.get("assertion").get("id").asString())
        .isEqualTo(PasskeyTestAuthenticator.credentialIdOf(credential));

    // 패스키를 지워도 감사 기록만으로 서명을 다시 검증할 수 있다
    jdbc.update("DELETE FROM passkey_credentials WHERE id = ?", passkeyId);
    assertThat(record.get("rpId").asString()).isEqualTo(PasskeyTestAuthenticator.RP_ID);
    webAuthnVerifier.verifyAssertion(
        MAPPER.writeValueAsString(record.get("assertion")),
        MessageDigest.getInstance("SHA-256")
            .digest(record.get("signedPayload").asString().getBytes(StandardCharsets.UTF_8)),
        new WebAuthnClientDTO.StoredCredential(
            record.get("attestedCredentialData").asString(), 0, true, false, false, List.of()));

    // 서명 요청은 한 번만 쓴다
    assertThat(redisTemplate.hasKey("mandate:signing:" + session.userId())).isFalse();
    register(session, signingRequestId, credential)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("MANDATE410_1"));

    // 카드가 결제 권한에 묶인다
    cards(session)
        .andExpect(jsonPath("$.result.paymentMethods[0].paymentMethodId").value(cardId))
        .andExpect(jsonPath("$.result.paymentMethods[0].linkedToMandate").value(true));
  }

  @Test
  void 다시_등록하면_이전_권한은_REVOKED가_되고_카드_연결이_바뀌며_이전_카드는_지울_수_있다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-replace");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long firstCard = registerCard(session.userId(), "bln_register_replace_1");
    long secondCard = registerCard(session.userId(), "bln_register_replace_2");

    long first = registerMandate(session, device, firstCard);
    // 묶인 카드는 지울 수 없다
    removeCard(session, firstCard)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT409_1"));

    long second = registerMandate(session, device, secondCard);

    Map<String, Object> previous =
        jdbc.queryForMap("SELECT status, revoked_at FROM mandates WHERE id = ?", first);
    assertThat(previous.get("status")).isEqualTo("REVOKED");
    assertThat(previous.get("revoked_at")).isNotNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT id FROM mandates WHERE user_id = ? AND status = 'ACTIVE'",
                Long.class,
                session.userId()))
        .isEqualTo(second);

    // 최근 등록 순: 두 번째 카드가 먼저다
    cards(session)
        .andExpect(jsonPath("$.result.paymentMethods[0].paymentMethodId").value(secondCard))
        .andExpect(jsonPath("$.result.paymentMethods[0].linkedToMandate").value(true))
        .andExpect(jsonPath("$.result.paymentMethods[1].paymentMethodId").value(firstCard))
        .andExpect(jsonPath("$.result.paymentMethods[1].linkedToMandate").value(false));
    removeCard(session, firstCard).andExpect(status().isOk());
  }

  @Test
  void 다른_원문에_한_서명이면_MANDATE400_2이고_그_서명_요청은_다시_쓸_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-other-payload");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_register_other_payload");

    String earlier = signingOptions(session, cardId);
    String earlierCredential = device.assertWith(earlier);
    String latest = signingOptions(session, cardId);
    String latestId = JsonPath.read(latest, "$.result.signingRequestId");

    // 새 서명 요청 ID에 예전 원문의 서명을 붙인다
    register(session, latestId, earlierCredential)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MANDATE400_2"));
    register(session, latestId, device.assertWith(latest))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("MANDATE410_1"));
    assertThat(mandateCount(session.userId())).isZero();
  }

  @Test
  void 남의_패스키로_한_서명이면_MANDATE400_2() throws Exception {
    Session me = stepUp.verifiedLogin("mandate-register-me");
    stepUp.registerPasskey(me, new PasskeyTestAuthenticator(), null);
    long cardId = registerCard(me.userId(), "bln_register_me");
    Session other = stepUp.verifiedLogin("mandate-register-other");
    PasskeyTestAuthenticator othersDevice = new PasskeyTestAuthenticator();
    long othersPasskey = stepUp.registerPasskey(other, othersDevice, null);
    String othersCredentialId =
        jdbc.queryForObject(
            "SELECT credential_id FROM passkey_credentials WHERE id = ?",
            String.class,
            othersPasskey);

    String options = signingOptions(me, cardId);
    register(
            me,
            JsonPath.read(options, "$.result.signingRequestId"),
            othersDevice.assertWith(options, othersCredentialId))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MANDATE400_2"));
    assertThat(mandateCount(me.userId())).isZero();
  }

  @Test
  void credential_형식이_틀리면_MANDATE400_2이고_서명_요청은_그대로_남는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-format");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_register_format");

    String options = signingOptions(session, cardId);
    String signingRequestId = JsonPath.read(options, "$.result.signingRequestId");
    register(session, signingRequestId, "{\"id\":\"x\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MANDATE400_2"));

    register(session, signingRequestId, device.assertWith(options)).andExpect(status().isCreated());
  }

  @Test
  void 다른_로그인_세션에서_보내면_MANDATE410_1() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-session");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_register_session");
    String options = signingOptions(session, cardId);

    Session another = stepUp.verifiedLogin("mandate-register-session");
    assertThat(another.userId()).isEqualTo(session.userId());
    register(
            another,
            JsonPath.read(options, "$.result.signingRequestId"),
            device.assertWith(options))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("MANDATE410_1"));
    assertThat(mandateCount(session.userId())).isZero();
  }

  @Test
  void 서명_준비_뒤에_카드를_지웠으면_PAYMENT404_2이고_감사_기록도_남기지_않는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-card-gone");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_register_card_gone");
    String options = signingOptions(session, cardId);
    long auditSize = auditSize();

    paymentMethodService.delete(session.userId(), cardId);
    register(
            session,
            JsonPath.read(options, "$.result.signingRequestId"),
            device.assertWith(options))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PAYMENT404_2"));
    assertThat(mandateCount(session.userId())).isZero();
    assertThat(auditSize()).isEqualTo(auditSize);
  }

  @Test
  void 필수_값이_없으면_COMMON400_1이고_토큰이_없으면_401() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-invalid");
    mockMvc
        .perform(
            post("/mandates")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"signingRequestId\":\"\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));

    mockMvc
        .perform(
            post("/mandates")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"signingRequestId\":\"msr_1\",\"credential\":{}}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401"));
  }

  @Test
  void 삭제가_카드를_잡고_있는_동안_권한_연결은_기다렸다가_삭제된_카드로_보고_PAYMENT404_2() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-race-delete-first");
    long cardId = registerCard(session.userId(), "bln_register_race_1");

    // 삭제가 연결 여부를 확인하고 PG를 부른 뒤 커밋하기 전에 멈춘다
    Future<Throwable> link =
        whileHolding(
            () -> paymentMethodService.delete(session.userId(), cardId),
            () ->
                paymentMethodService.linkMandate(
                    session.userId(), cardId, 999L, LocalDate.parse("2027-11-30")));

    assertThat(link.get(10, TimeUnit.SECONDS))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    assertThat(
            jdbc.queryForMap("SELECT status, mandate_id FROM payment_methods WHERE id = ?", cardId))
        .containsEntry("status", "DELETED")
        .containsEntry("mandate_id", null);
  }

  @Test
  void 권한_연결이_카드를_잡고_있는_동안_삭제는_기다렸다가_묶인_카드로_보고_PAYMENT409_1() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-race-link-first");
    long cardId = registerCard(session.userId(), "bln_register_race_2");

    Future<Throwable> delete =
        whileHolding(
            () ->
                paymentMethodService.linkMandate(
                    session.userId(), cardId, 999L, LocalDate.parse("2027-11-30")),
            () -> paymentMethodService.delete(session.userId(), cardId));

    assertThat(delete.get(10, TimeUnit.SECONDS))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e ->
                assertThat(e.getErrorCode())
                    .isEqualTo(PaymentErrorCode.PAYMENT_METHOD_LINKED_TO_MANDATE));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM payment_methods WHERE id = ?", String.class, cardId))
        .isEqualTo("ACTIVE");
  }

  @Test
  void 유효기간이_지난_권한의_카드를_지우는_동안_연결을_풀어도_카드는_DELETED로_남는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-register-race-unlink");
    long cardId = registerCard(session.userId(), "bln_register_race_3");
    // 어제(2026-11-30) 끝난 권한에 묶인 카드는 지울 수 있다
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status ->
            paymentMethodService.linkMandate(
                session.userId(), cardId, 998L, LocalDate.parse("2026-11-30")));

    Future<Throwable> unlink =
        whileHolding(
            () -> paymentMethodService.delete(session.userId(), cardId),
            () -> paymentMethodService.unlinkMandate(session.userId(), cardId, 998L));

    assertThat(unlink.get(10, TimeUnit.SECONDS)).isNull();
    assertThat(
            jdbc.queryForMap("SELECT status, mandate_id FROM payment_methods WHERE id = ?", cardId))
        .containsEntry("status", "DELETED")
        .containsEntry("mandate_id", null);
  }

  /**
   * {@code first}를 트랜잭션 안에서 실행하고 커밋하기 전에 멈춘 채, 다른 스레드의 트랜잭션에서 {@code second}를 시작한다. {@code second}가
   * 기다리는 것을 확인한 뒤 {@code first}를 커밋하고, {@code second}가 던진 예외(없으면 null)를 돌려준다.
   */
  private Future<Throwable> whileHolding(Runnable first, Runnable second) throws Exception {
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> holder =
          pool.submit(() ->
              transaction.executeWithoutResult(status -> {
                first.run();
                held.countDown();
                try {
                  release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
              }));
      assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
      Future<Throwable> waiter =
          pool.submit(() -> {
            try {
              transaction.executeWithoutResult(status -> second.run());
              return null;
            } catch (Throwable e) {
              return e;
            }
          });
      // 먼저 잡은 쪽이 커밋하기 전에는 끝나지 않는다
      Thread.sleep(500);
      assertThat(waiter.isDone()).isFalse();
      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
      waiter.get(10, TimeUnit.SECONDS);
      return waiter;
    } finally {
      release.countDown();
      pool.shutdown();
    }
  }

  private long registerMandate(Session session, PasskeyTestAuthenticator device, long cardId)
      throws Exception {
    String options = signingOptions(session, cardId);
    String body =
        register(
                session,
                JsonPath.read(options, "$.result.signingRequestId"),
                device.assertWith(options))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return ((Number) JsonPath.read(body, "$.result.mandateId")).longValue();
  }

  /** 카드 등록 API의 재확인은 이 테스트의 관심사가 아니라 서비스로 바로 등록한다(Mock PG). */
  private long registerCard(Long userId, String authKey) {
    String customerKey = paymentMethodService.customerKey(userId);
    return paymentMethodService
        .register(userId, new PaymentMethodReqDTO.Register(authKey, customerKey))
        .paymentMethodId();
  }

  private String signingOptions(Session session, long cardId) throws Exception {
    return mockMvc
        .perform(
            post("/mandates/signing-options")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"paymentMethodId\":"
                        + cardId
                        + ",\"perPaymentLimit\":300000,\"monthlyLimit\":1000000"
                        + ",\"allowFlight\":true,\"allowStay\":true,\"allowExperience\":false"
                        + ",\"termType\":\"ONE_YEAR\",\"approvalMode\":\"PASSKEY_EVERY_PAYMENT\"}"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private ResultActions register(Session session, String signingRequestId, String credential)
      throws Exception {
    return mockMvc.perform(
        post("/mandates")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"signingRequestId\":\""
                    + signingRequestId
                    + "\",\"credential\":"
                    + credential
                    + "}"));
  }

  private ResultActions cards(Session session) throws Exception {
    return mockMvc
        .perform(get("/payment-methods").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
  }

  /** 패스키로 재확인한 것으로 치고 지운다. */
  private ResultActions removeCard(Session session, long cardId) throws Exception {
    return mockMvc.perform(
        delete("/payment-methods/{id}", cardId)
            .header("Authorization", session.bearer())
            .header(
                StepUpTestSupport.HEADER,
                stepUp.tokenFor(
                    session, StepUpAction.PAYMENT_METHOD_DELETE, String.valueOf(cardId))));
  }

  private int mandateCount(Long userId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM mandates WHERE user_id = ?", Integer.class, userId);
  }

  private static long auditSize() throws IOException {
    Path file = AUDIT_DIR.resolve("mandates.jsonl");
    return Files.exists(file) ? Files.size(file) : 0;
  }

  private static String lineAt(String location) throws IOException {
    int hash = location.lastIndexOf('#');
    try (RandomAccessFile raf = new RandomAccessFile(location.substring(0, hash), "r")) {
      raf.seek(Long.parseLong(location.substring(hash + 1)));
      return new String(
          raf.readLine().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }
  }

  private static Path tempDir() {
    try {
      return Files.createTempDirectory("trupass-audit-");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
