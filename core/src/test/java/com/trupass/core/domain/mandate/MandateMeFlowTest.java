package com.trupass.core.domain.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 내 결제 권한 조회: 로그인 → 패스키 등록 → 카드 등록 → 서명 준비 → 가짜 인증기로 서명 → 결제 권한 등록 → GET /mandates/me. Google 검증만
 * 가짜로 바꾸고 실제 DB · Redis · Mock PG · 로컬 파일 감사 보관소(임시 폴더)를 쓴다. 시계는 {@link ClockOverride#T0}(KST
 * 2026-12-01 09:00)에서 시작한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class MandateMeFlowTest {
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

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(ClockOverride.T0);
  }

  @Test
  void 등록_전에는_미등록이고_등록하면_등록_응답과_같은_권한이_보인다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-me-ok");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_me_ok");

    me(session)
        .andExpect(jsonPath("$.code").value("COMMON200"))
        .andExpect(jsonPath("$.result.registered").value(false))
        .andExpect(jsonPath("$.result.mandate").value(nullValue()));

    String registered = registerMandate(session, device, cardId);
    long mandateId = ((Number) JsonPath.read(registered, "$.result.mandateId")).longValue();
    assertThat(JsonPath.<Integer>read(registered, "$.result.monthlyUsedAmount")).isZero();

    String body =
        me(session)
            .andExpect(jsonPath("$.result.registered").value(true))
            .andExpect(jsonPath("$.result.mandate.mandateId").value(mandateId))
            .andExpect(
                jsonPath("$.result.mandate.mandateNo")
                    .value("TP-M-261201" + String.format("%02d", mandateId)))
            .andExpect(jsonPath("$.result.mandate.holderName").value("여행자"))
            .andExpect(jsonPath("$.result.mandate.paymentMethod.paymentMethodId").value(cardId))
            .andExpect(jsonPath("$.result.mandate.paymentMethod.cardCompany").value("목업카드"))
            .andExpect(jsonPath("$.result.mandate.perPaymentLimit").value(300000))
            .andExpect(jsonPath("$.result.mandate.monthlyLimit").value(1000000))
            .andExpect(jsonPath("$.result.mandate.allowFlight").value(true))
            .andExpect(jsonPath("$.result.mandate.allowStay").value(true))
            .andExpect(jsonPath("$.result.mandate.allowExperience").value(false))
            .andExpect(jsonPath("$.result.mandate.termType").value("ONE_YEAR"))
            .andExpect(jsonPath("$.result.mandate.validFrom").value("2026-12-01"))
            .andExpect(jsonPath("$.result.mandate.validUntil").value("2027-11-30"))
            .andExpect(jsonPath("$.result.mandate.approvalMode").value("PASSKEY_EVERY_PAYMENT"))
            .andExpect(jsonPath("$.result.mandate.status").value("ACTIVE"))
            .andExpect(jsonPath("$.result.mandate.signedAt").value("2026-12-01T00:00:00Z"))
            .andExpect(jsonPath("$.result.mandate.revokedAt").doesNotExist())
            .andExpect(jsonPath("$.result.mandate.monthlyUsedAmount").value(0))
            .andReturn()
            .getResponse()
            .getContentAsString();

    // 등록 응답과 같은 모양이다
    assertThat(JsonPath.<Object>read(body, "$.result.mandate"))
        .isEqualTo(JsonPath.read(registered, "$.result"));
  }

  @Test
  void 다시_등록하면_새_권한만_보인다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-me-replace");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long firstCard = registerCard(session.userId(), "bln_me_replace_1");
    long secondCard = registerCard(session.userId(), "bln_me_replace_2");
    registerMandate(session, device, firstCard);

    String second = registerMandate(session, device, secondCard);

    me(session)
        .andExpect(jsonPath("$.result.registered").value(true))
        .andExpect(
            jsonPath("$.result.mandate.mandateId")
                .value(((Number) JsonPath.read(second, "$.result.mandateId")).longValue()))
        .andExpect(jsonPath("$.result.mandate.paymentMethod.paymentMethodId").value(secondCard))
        .andExpect(jsonPath("$.result.mandate.status").value("ACTIVE"));
  }

  @Test
  void 유효기간_마지막_날까지는_등록됨이고_다음_날부터_미등록이다() throws Exception {
    String sub = "mandate-me-expiry";
    Session session = stepUp.verifiedLogin(sub);
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    String registered =
        registerMandate(session, device, registerCard(session.userId(), "bln_me_expiry"));
    long mandateId = ((Number) JsonPath.read(registered, "$.result.mandateId")).longValue();

    // 유효기간 끝은 2027-11-30(KST). 시계를 옮기면 이전 토큰이 만료되니 다시 로그인한다
    clock.set(Instant.parse("2027-11-30T14:59:00Z")); // KST 2027-11-30 23:59
    me(stepUp.verifiedLogin(sub))
        .andExpect(jsonPath("$.result.registered").value(true))
        .andExpect(jsonPath("$.result.mandate.mandateId").value(mandateId));

    clock.set(Instant.parse("2027-11-30T15:00:00Z")); // KST 2027-12-01 00:00
    me(stepUp.verifiedLogin(sub))
        .andExpect(jsonPath("$.result.registered").value(false))
        .andExpect(jsonPath("$.result.mandate").value(nullValue()));

    // 만료 배치가 없어 행은 ACTIVE 그대로지만 조회에서는 만료로 본다
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM mandates WHERE id = ?", String.class, mandateId))
        .isEqualTo("ACTIVE");
  }

  @Test
  void 남의_결제_권한은_보이지_않는다() throws Exception {
    Session owner = stepUp.verifiedLogin("mandate-me-owner");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(owner, device, null);
    registerMandate(owner, device, registerCard(owner.userId(), "bln_me_owner"));

    Session other = stepUp.verifiedLogin("mandate-me-other");

    me(other)
        .andExpect(jsonPath("$.result.registered").value(false))
        .andExpect(jsonPath("$.result.mandate").value(nullValue()));
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mockMvc.perform(get("/mandates/me")).andExpect(status().isUnauthorized());
  }

  private ResultActions me(Session session) throws Exception {
    return mockMvc
        .perform(get("/mandates/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
  }

  /** 서명 준비 → 가짜 인증기로 서명 → 등록. 등록 응답 본문을 돌려준다. */
  private String registerMandate(Session session, PasskeyTestAuthenticator device, long cardId)
      throws Exception {
    String options =
        mockMvc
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
    return mockMvc
        .perform(
            post("/mandates")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"signingRequestId\":\""
                        + JsonPath.read(options, "$.result.signingRequestId")
                        + "\",\"credential\":"
                        + device.assertWith(options)
                        + "}"))
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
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
