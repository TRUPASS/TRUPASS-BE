package com.trupass.core.domain.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 결제 권한 서명 준비: 로그인 → 패스키 등록 → 카드 등록 → POST /mandates/signing-options. Google 검증만 가짜로 바꾸고 실제 DB ·
 * Redis · Mock PG와 가짜 인증기({@link PasskeyTestAuthenticator})를 쓴다. 시계는 {@link ClockOverride#T0}(KST
 * 2026-12-01 09:00)에 고정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class MandateSigningFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired MockMvc mockMvc;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redisTemplate;
  @Autowired StepUpTestSupport stepUp;
  @Autowired PaymentMethodService paymentMethodService;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(ClockOverride.T0);
  }

  @Test
  void 서명_준비를_하면_권한_증명서와_원문_해시를_challenge로_한_패스키_옵션을_준다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-ok");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    long passkeyId = stepUp.registerPasskey(session, device, null);
    long cardId = registerCard(session.userId(), "bln_mandate_ok");

    String body =
        signingOptions(session, request(cardId, "ONE_YEAR", null))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("COMMON200"))
            .andExpect(jsonPath("$.result.signingRequestId").value(startsWith("msr_")))
            .andExpect(jsonPath("$.result.document.holderName").value("여행자"))
            .andExpect(jsonPath("$.result.document.email").value("mandate-ok@example.com"))
            .andExpect(jsonPath("$.result.document.cardCompany").value("목업카드"))
            .andExpect(jsonPath("$.result.document.perPaymentLimit").value(300000))
            .andExpect(jsonPath("$.result.document.monthlyLimit").value(1000000))
            .andExpect(jsonPath("$.result.document.allowedItems.length()").value(2))
            .andExpect(jsonPath("$.result.document.allowedItems[0]").value("FLIGHT"))
            .andExpect(jsonPath("$.result.document.allowedItems[1]").value("STAY"))
            .andExpect(jsonPath("$.result.document.validFrom").value("2026-12-01"))
            .andExpect(jsonPath("$.result.document.validUntil").value("2027-11-30"))
            .andExpect(jsonPath("$.result.document.approvalMode").value("PASSKEY_EVERY_PAYMENT"))
            .andExpect(jsonPath("$.result.publicKey.rpId").value(PasskeyTestAuthenticator.RP_ID))
            .andExpect(jsonPath("$.result.publicKey.userVerification").value("required"))
            .andExpect(jsonPath("$.result.publicKey.allowCredentials.length()").value(1))
            .andExpect(jsonPath("$.result.expiresAt").value("2026-12-01T00:05:00Z"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    // challenge 는 서명 원문의 SHA-256 이다
    String signedPayload = JsonPath.read(body, "$.result.signedPayload");
    String challenge = JsonPath.read(body, "$.result.publicKey.challenge");
    assertThat(challenge).isEqualTo(base64Url(sha256(signedPayload)));
    assertThat(signedPayload)
        .contains("\"type\":\"trupass.mandate.v1\"")
        .contains("\"paymentMethodId\":" + cardId)
        .contains("\"userId\":" + session.userId());

    // 등록한 패스키만 허용하고, 그 기기로 서명할 수 있다
    String credentialId =
        jdbc.queryForObject(
            "SELECT credential_id FROM passkey_credentials WHERE id = ?", String.class, passkeyId);
    assertThat(JsonPath.<String>read(body, "$.result.publicKey.allowCredentials[0].id"))
        .isEqualTo(credentialId);
    String clientData =
        new String(
            Base64.getUrlDecoder()
                .decode(
                    JsonPath.<String>read(device.assertWith(body), "$.response.clientDataJSON")),
            StandardCharsets.UTF_8);
    assertThat(JsonPath.<String>read(clientData, "$.challenge")).isEqualTo(challenge);

    // 서명 요청은 Redis 에만 남고, 지금 로그인 세션에 묶인다
    String saved = redisTemplate.opsForValue().get("mandate:signing:" + session.userId());
    assertThat(saved)
        .contains(JsonPath.<String>read(body, "$.result.signingRequestId"))
        .contains(session.sessionId());
    assertThat(redisTemplate.getExpire("mandate:signing:" + session.userId())).isPositive();
  }

  @Test
  void 다시_준비하면_이전_서명_요청을_새_요청으로_바꾼다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-again");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);
    long cardId = registerCard(session.userId(), "bln_mandate_again");

    String first = signingRequestId(signingOptions(session, request(cardId, "SIX_MONTHS", null)));
    String second = signingRequestId(signingOptions(session, request(cardId, "SIX_MONTHS", null)));

    assertThat(second).isNotEqualTo(first);
    assertThat(redisTemplate.opsForValue().get("mandate:signing:" + session.userId()))
        .contains(second)
        .doesNotContain(first);
  }

  @Test
  void CUSTOM은_고른_날짜까지이고_1년을_넘으면_MANDATE400_1() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-custom");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);
    long cardId = registerCard(session.userId(), "bln_mandate_custom");

    signingOptions(session, request(cardId, "CUSTOM", "2027-11-30"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.document.validUntil").value("2027-11-30"));
    signingOptions(session, request(cardId, "CUSTOM", "2027-12-01"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MANDATE400_1"));
    signingOptions(session, request(cardId, "CUSTOM", "2026-11-30"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MANDATE400_1"));
  }

  @Test
  void 입력_형식이_틀리면_COMMON400_1() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-invalid");

    // 월 한도가 1회 한도보다 작다
    signingOptions(
            session,
            """
            {"paymentMethodId":1,"perPaymentLimit":500000,"monthlyLimit":100000,
             "allowFlight":true,"allowStay":false,"allowExperience":false,
             "termType":"ONE_YEAR","approvalMode":"PASSKEY_EVERY_PAYMENT"}
            """)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    // 허용 항목이 없다
    signingOptions(
            session,
            """
            {"paymentMethodId":1,"perPaymentLimit":100000,"monthlyLimit":500000,
             "allowFlight":false,"allowStay":false,"allowExperience":false,
             "termType":"ONE_YEAR","approvalMode":"PASSKEY_EVERY_PAYMENT"}
            """)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    // CUSTOM 인데 validUntil 이 없다
    signingOptions(session, request(1L, "CUSTOM", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  @Test
  void 남의_카드나_삭제한_카드면_PAYMENT404_2이고_저장하지_않는다() throws Exception {
    Session me = stepUp.verifiedLogin("mandate-card-me");
    stepUp.registerPasskey(me, new PasskeyTestAuthenticator(), null);
    Session other = stepUp.verifiedLogin("mandate-card-other");
    long othersCard = registerCard(other.userId(), "bln_mandate_others");

    signingOptions(me, request(othersCard, "ONE_YEAR", null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PAYMENT404_2"));
    signingOptions(me, request(999_999L, "ONE_YEAR", null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PAYMENT404_2"));

    long deleted = registerCard(me.userId(), "bln_mandate_deleted");
    paymentMethodService.delete(me.userId(), deleted);
    signingOptions(me, request(deleted, "ONE_YEAR", null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PAYMENT404_2"));

    assertThat(redisTemplate.hasKey("mandate:signing:" + me.userId())).isFalse();
  }

  @Test
  void 패스키가_없으면_PASSKEY403_1이고_저장하지_않는다() throws Exception {
    Session session = stepUp.verifiedLogin("mandate-no-passkey");
    long cardId = registerCard(session.userId(), "bln_mandate_no_passkey");

    signingOptions(session, request(cardId, "ONE_YEAR", null))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_1"));

    assertThat(redisTemplate.hasKey("mandate:signing:" + session.userId())).isFalse();
  }

  @Test
  void 토큰이_없으면_401() throws Exception {
    mockMvc
        .perform(
            post("/mandates/signing-options")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request(1L, "ONE_YEAR", null)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401"));
  }

  /** 카드 등록 API의 재확인은 이 테스트의 관심사가 아니라 서비스로 바로 등록한다(Mock PG). 패스키가 생기지 않는다. */
  private long registerCard(Long userId, String authKey) {
    String customerKey = paymentMethodService.customerKey(userId);
    return paymentMethodService
        .register(userId, new PaymentMethodReqDTO.Register(authKey, customerKey))
        .paymentMethodId();
  }

  private ResultActions signingOptions(Session session, String body) throws Exception {
    return mockMvc.perform(
        post("/mandates/signing-options")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private static String request(long paymentMethodId, String termType, String validUntil) {
    String until = validUntil == null ? "" : ",\"validUntil\":\"" + validUntil + "\"";
    return "{\"paymentMethodId\":"
        + paymentMethodId
        + ",\"perPaymentLimit\":300000,\"monthlyLimit\":1000000"
        + ",\"allowFlight\":true,\"allowStay\":true,\"allowExperience\":false"
        + ",\"termType\":\""
        + termType
        + "\""
        + until
        + ",\"approvalMode\":\"PASSKEY_EVERY_PAYMENT\"}";
  }

  private static String signingRequestId(ResultActions result) throws Exception {
    return JsonPath.read(
        result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
        "$.result.signingRequestId");
  }

  private static byte[] sha256(String text) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
  }

  private static String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
