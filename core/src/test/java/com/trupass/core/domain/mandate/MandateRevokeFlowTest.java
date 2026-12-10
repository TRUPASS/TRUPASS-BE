package com.trupass.core.domain.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.service.MandateRevokeService;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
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

/**
 * 결제 권한 폐기: 로그인 → 패스키 등록 → 카드 등록 → 서명 준비 → 가짜 인증기로 서명 → 결제 권한 등록 → DELETE /mandates/{mandateId},
 * 그리고 회원 탈퇴. Google 검증만 가짜로 바꾸고 실제 DB · Redis · Mock PG · 로컬 파일 감사 보관소(임시 폴더)를 쓴다. 시계는 {@link
 * ClockOverride#T0}(KST 2026-12-01 09:00)에서 시작한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class MandateRevokeFlowTest {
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
  @Autowired StepUpTestSupport stepUp;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired MandateRevokeService mandateRevokeService;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(ClockOverride.T0);
  }

  @Test
  void 폐기하면_미등록이_되고_증명서는_REVOKED로_보이며_카드를_지울_수_있다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-ok");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_revoke_ok");
    long mandateId = idOf(registerMandate(session, device, cardId));

    // 묶인 카드는 폐기 전에는 지울 수 없다
    removeCard(session, cardId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT409_1"));

    clock.set(ClockOverride.T0.plusSeconds(60));
    revoke(session, mandateId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("COMMON200"))
        .andExpect(jsonPath("$.result.mandateId").value(mandateId))
        .andExpect(jsonPath("$.result.status").value("REVOKED"))
        .andExpect(jsonPath("$.result.revokedAt").value("2026-12-01T00:01:00Z"));

    assertThat(
            jdbc.queryForMap(
                "SELECT status, revoked_at IS NOT NULL AS revoked FROM mandates WHERE id = ?",
                mandateId))
        .containsEntry("status", "REVOKED")
        .containsEntry("revoked", true);
    mockMvc
        .perform(get("/mandates/me").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.registered").value(false))
        .andExpect(jsonPath("$.result.mandate").value(nullValue()));
    mockMvc
        .perform(get("/mandates/{id}", mandateId).header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("REVOKED"))
        .andExpect(jsonPath("$.result.revokedAt").value("2026-12-01T00:01:00Z"));
    mockMvc
        .perform(get("/payment-methods").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.paymentMethods[0].paymentMethodId").value(cardId))
        .andExpect(jsonPath("$.result.paymentMethods[0].linkedToMandate").value(false));

    // 연결이 풀려 카드를 지울 수 있다
    removeCard(session, cardId).andExpect(status().isOk());
  }

  @Test
  void 이미_폐기한_권한을_다시_폐기하면_409이고_폐기_시각은_그대로다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-twice");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long mandateId =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_twice")));
    revoke(session, mandateId).andExpect(status().isOk());

    clock.set(ClockOverride.T0.plusSeconds(60));
    revoke(session, mandateId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MANDATE409_1"));
    mockMvc
        .perform(get("/mandates/{id}", mandateId).header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.revokedAt").value("2026-12-01T00:00:00Z"));
  }

  @Test
  void 새로_등록해_자동_폐기된_이전_권한도_409다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-replaced");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long first =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_rep1")));
    long second =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_rep2")));

    revoke(session, first)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MANDATE409_1"));
    // 새 권한은 그대로다
    mockMvc
        .perform(get("/mandates/me").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.mandate.mandateId").value(second));
  }

  @Test
  void 유효기간이_지난_권한은_409이고_행은_바꾸지_않는다() throws Exception {
    String sub = "mandate-revoke-expired";
    Session session = stepUp.verifiedLogin(sub);
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long mandateId =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_exp")));

    // 유효기간 끝은 2027-11-30(KST). 시계를 옮기면 이전 토큰이 만료되니 다시 로그인한다
    clock.set(Instant.parse("2027-11-30T15:00:00Z")); // KST 2027-12-01 00:00
    revoke(stepUp.verifiedLogin(sub), mandateId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MANDATE409_1"));
    assertThat(jdbc.queryForMap("SELECT status, revoked_at FROM mandates WHERE id = ?", mandateId))
        .containsEntry("status", "ACTIVE")
        .containsEntry("revoked_at", null);
  }

  @Test
  void 남의_권한과_없는_권한은_404이고_남의_권한은_그대로다() throws Exception {
    Session owner = stepUp.verifiedLogin("mandate-revoke-owner");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(owner, device, null);
    long mandateId =
        idOf(registerMandate(owner, device, registerCard(owner.userId(), "bln_revoke_owner")));
    Session other = stepUp.verifiedLogin("mandate-revoke-other");

    revoke(other, mandateId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("MANDATE404_1"));
    revoke(owner, mandateId + 1000)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("MANDATE404_1"));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM mandates WHERE id = ?", String.class, mandateId))
        .isEqualTo("ACTIVE");
  }

  @Test
  void 같은_권한을_동시에_폐기하면_먼저_잡은_쪽만_폐기하고_기다린_쪽은_409다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-race");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long mandateId =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_race")));

    Future<Throwable> second =
        whileHolding(
            () -> mandateRevokeService.revoke(session.userId(), mandateId),
            () -> mandateRevokeService.revoke(session.userId(), mandateId));

    assertThat(second.get(10, TimeUnit.SECONDS))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.MANDATE_ALREADY_CLOSED));
  }

  @Test
  void 폐기가_먼저_커밋되면_새_등록은_기다렸다가_폐기_시각을_덮어쓰지_않는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-register-race");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long first =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_revoke_rr1")));
    String options = signingOptions(session, registerCard(session.userId(), "bln_revoke_rr2"));

    // 폐기가 권한을 잡고 있는 동안 등록이 들어온다. 등록은 1분 뒤 시각으로 돈다.
    Future<Throwable> register =
        whileHolding(
            () -> {
              mandateRevokeService.revoke(session.userId(), first);
              clock.set(ClockOverride.T0.plusSeconds(60));
            },
            () -> {
              try {
                submit(session, options, device).andExpect(status().isCreated());
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });

    assertThat(register.get(10, TimeUnit.SECONDS)).isNull();
    assertThat(jdbc.queryForMap("SELECT status, revoked_at FROM mandates WHERE id = ?", first))
        .containsEntry("status", "REVOKED")
        .containsEntry("revoked_at", Timestamp.from(ClockOverride.T0));
  }

  @Test
  void 탈퇴하면_유효한_권한이_폐기되고_카드_연결이_풀린다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-revoke-withdraw");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_revoke_withdraw");
    long mandateId = idOf(registerMandate(session, device, cardId));

    mockMvc
        .perform(
            delete("/users/me")
                .header("Authorization", session.bearer())
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(session, StepUpAction.USER_WITHDRAW, null)))
        .andExpect(status().isOk());

    Map<String, Object> mandate =
        jdbc.queryForMap(
            "SELECT status, revoked_at IS NOT NULL AS revoked FROM mandates WHERE id = ?",
            mandateId);
    assertThat(mandate).containsEntry("status", "REVOKED").containsEntry("revoked", true);
    assertThat(
            jdbc.queryForMap(
                "SELECT mandate_id, mandate_valid_until FROM payment_methods WHERE id = ?", cardId))
        .containsEntry("mandate_id", null)
        .containsEntry("mandate_valid_until", null);
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mockMvc.perform(delete("/mandates/{mandateId}", 1)).andExpect(status().isUnauthorized());
  }

  private ResultActions revoke(Session session, long mandateId) throws Exception {
    return mockMvc.perform(
        delete("/mandates/{mandateId}", mandateId).header("Authorization", session.bearer()));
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

  private static long idOf(String body) {
    return ((Number) JsonPath.read(body, "$.result.mandateId")).longValue();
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

  /** 서명 준비 → 가짜 인증기로 서명 → 등록. 등록 응답 본문을 돌려준다. */
  private String registerMandate(Session session, PasskeyTestAuthenticator device, long cardId)
      throws Exception {
    return submit(session, signingOptions(session, cardId), device)
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /** 서명 준비 응답 본문. */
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

  /** 서명 준비 응답에 가짜 인증기로 서명해 등록을 보낸다. */
  private ResultActions submit(Session session, String options, PasskeyTestAuthenticator device)
      throws Exception {
    return mockMvc.perform(
        post("/mandates")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"signingRequestId\":\""
                    + JsonPath.read(options, "$.result.signingRequestId")
                    + "\",\"credential\":"
                    + device.assertWith(options)
                    + "}"));
  }

  /** 카드 등록 API의 재확인은 이 테스트의 관심사가 아니라 서비스로 바로 등록한다(Mock PG). */
  private long registerCard(Long userId, String authKey) {
    String customerKey = paymentMethodService.customerKey(userId);
    return paymentMethodService
        .register(userId, new PaymentMethodReqDTO.Register(authKey, customerKey))
        .paymentMethodId();
  }

  private static Path tempDir() {
    try {
      return Files.createTempDirectory("trupass-audit-");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
