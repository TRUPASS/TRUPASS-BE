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
import java.util.Map;
import java.util.stream.Stream;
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
 * 권한 증명서 조회: 로그인 → 패스키 등록 → 카드 등록 → 서명 준비 → 가짜 인증기로 서명 → 결제 권한 등록 → GET /mandates/{mandateId}.
 * Google 검증만 가짜로 바꾸고 실제 DB · Redis · Mock PG · 로컬 파일 감사 보관소(임시 폴더)를 쓴다. 시계는 {@link
 * ClockOverride#T0}(KST 2026-12-01 09:00)에서 시작한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class MandateCertificateFlowTest {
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
  void 등록한_권한을_조회하면_등록_응답에_서명_원문이_더해지고_서명_값은_없다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-cert-ok");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_cert_ok");
    String registered = registerMandate(session, device, cardId);
    long mandateId = idOf(registered);

    String body =
        certificate(session, mandateId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("COMMON200"))
            .andExpect(jsonPath("$.result.status").value("ACTIVE"))
            .andExpect(jsonPath("$.result.passkeyDeviceName").value(nullValue()))
            .andExpect(jsonPath("$.result.assertion").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // 등록 응답의 필드는 값까지 그대로이고, 원문과 기기 이름만 더해진다
    Map<String, Object> certificate = JsonPath.read(body, "$.result");
    Map<String, Object> mandate = JsonPath.read(registered, "$.result");
    assertThat(certificate).containsAllEntriesOf(mandate);
    assertThat(certificate.keySet())
        .containsExactlyInAnyOrderElementsOf(
            Stream.concat(
                    mandate.keySet().stream(), Stream.of("passkeyDeviceName", "signedPayload"))
                .toList());

    // 원문은 서명한 것(DB에 남긴 값)과 같다
    assertThat(JsonPath.<String>read(body, "$.result.signedPayload"))
        .isEqualTo(
            jdbc.queryForObject(
                "SELECT signed_payload FROM mandates WHERE id = ?", String.class, mandateId));
  }

  @Test
  void 서명에_쓴_패스키의_기기_이름이_나오고_패스키를_지워도_남는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-cert-device");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String options =
        stepUp.registrationOptions(session, null).andReturn().getResponse().getContentAsString();
    stepUp
        .registrationVerify(session, device.register(options), "Mac · Chrome")
        .andExpect(status().isCreated());
    long mandateId =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_cert_device")));

    certificate(session, mandateId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passkeyDeviceName").value("Mac · Chrome"));

    jdbc.update("DELETE FROM passkey_credentials WHERE user_id = ?", session.userId());
    certificate(session, mandateId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passkeyDeviceName").value("Mac · Chrome"));
  }

  @Test
  void 다시_등록하면_이전_권한은_REVOKED와_폐기_시각으로_조회된다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-cert-replace");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long first =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_cert_r1")));

    clock.set(ClockOverride.T0.plusSeconds(60));
    long second =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_cert_r2")));

    certificate(session, first)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("REVOKED"))
        .andExpect(jsonPath("$.result.revokedAt").value("2026-12-01T00:01:00Z"));
    certificate(session, second)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("ACTIVE"))
        .andExpect(jsonPath("$.result.revokedAt").value(nullValue()));
  }

  @Test
  void 유효기간이_지난_권한도_EXPIRED로_조회된다() throws Exception {
    String sub = "mandate-cert-expiry";
    Session session = stepUp.verifiedLogin(sub);
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long mandateId =
        idOf(registerMandate(session, device, registerCard(session.userId(), "bln_cert_expiry")));

    // 유효기간 끝은 2027-11-30(KST). 시계를 옮기면 이전 토큰이 만료되니 다시 로그인한다
    clock.set(Instant.parse("2027-11-30T15:00:00Z")); // KST 2027-12-01 00:00
    certificate(stepUp.verifiedLogin(sub), mandateId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("EXPIRED"))
        .andExpect(jsonPath("$.result.revokedAt").value(nullValue()))
        .andExpect(jsonPath("$.result.validUntil").value("2027-11-30"));
  }

  @Test
  void 남의_권한과_없는_권한은_404이고_숫자가_아닌_ID는_400이다() throws Exception {
    Session owner = stepUp.verifiedLogin("mandate-cert-owner");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(owner, device, null);
    long mandateId =
        idOf(registerMandate(owner, device, registerCard(owner.userId(), "bln_cert_owner")));
    Session other = stepUp.verifiedLogin("mandate-cert-other");

    certificate(other, mandateId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("MANDATE404_1"));
    certificate(owner, mandateId + 1000)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("MANDATE404_1"));
    certificate(owner, "abc")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400"));
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mockMvc.perform(get("/mandates/{mandateId}", 1)).andExpect(status().isUnauthorized());
  }

  private ResultActions certificate(Session session, Object mandateId) throws Exception {
    return mockMvc.perform(
        get("/mandates/{mandateId}", mandateId).header("Authorization", session.bearer()));
  }

  private static long idOf(String body) {
    return ((Number) JsonPath.read(body, "$.result.mandateId")).longValue();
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
