package com.trupass.core.domain.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 민감 동작 직전의 패스키 재확인: {@code /step-up/options} → 서명 → {@code /step-up/verify} → {@code
 * X-Step-Up-Token}으로 민감 요청. Google 검증만 가짜로 바꾸고 실제 DB · Redis · Mock PG와 가짜 인증기를 쓴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class StepUpFlowTest {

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

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(ClockOverride.T0);
  }

  @Test
  void 패스키가_없으면_재확인을_시작할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("su-none");

    for (StepUpAction action :
        new StepUpAction[] {
          StepUpAction.USER_WITHDRAW,
          StepUpAction.PAYMENT_METHOD_REGISTER,
          StepUpAction.PASSKEY_REGISTER
        }) {
      expectError(stepUp.stepUpOptions(session, action, null), 403, "PASSKEY403_1");
    }
    expectError(
        stepUp.stepUpOptions(session, StepUpAction.PAYMENT_METHOD_DELETE, "1"),
        403,
        "PASSKEY403_1");
  }

  @Test
  void 패스키로_재확인하고_받은_토큰으로_탈퇴한다() throws Exception {
    Session session = stepUp.verifiedLogin("su-withdraw");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    long passkeyId = stepUp.registerPasskey(session, device, null);
    clock.advance(Duration.ofMinutes(20));

    String options =
        stepUp
            .stepUpOptions(session, StepUpAction.USER_WITHDRAW, null)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("COMMON200"))
            .andExpect(jsonPath("$.result.publicKey.challenge").isString())
            .andExpect(jsonPath("$.result.publicKey.rpId").value("localhost"))
            .andExpect(jsonPath("$.result.publicKey.userVerification").value("required"))
            .andExpect(jsonPath("$.result.publicKey.allowCredentials.length()").value(1))
            .andExpect(jsonPath("$.result.publicKey.allowCredentials[0].type").value("public-key"))
            .andExpect(jsonPath("$.result.expiresIn").value(300))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String verified =
        stepUp
            .stepUpVerify(session, device.assertWith(options))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("COMMON200"))
            .andExpect(jsonPath("$.result.expiresIn").value(300))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String token = JsonPath.read(verified, "$.result.stepUpToken");
    assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
    // Redis에는 토큰 자체가 아니라 해시가 키로 남는다
    assertThat(redisTemplate.hasKey(tokenKey(token))).isTrue();
    assertThat(redisTemplate.hasKey("passkey:stepup-token:" + token)).isFalse();
    assertThat(
            jdbc.queryForObject(
                "select last_used_at is not null from passkey_credentials where id = ?",
                Boolean.class,
                passkeyId))
        .isTrue();

    withdraw(session, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isSuccess").value(true));

    me(session).andExpect(status().isUnauthorized());
    assertThat(withdrawn(session)).isTrue();
    assertThat(redisTemplate.hasKey(tokenKey(token))).isFalse();
  }

  @Test
  void 재확인_토큰은_한_번만_쓸_수_있다() throws Exception {
    Session session = stepUp.verifiedLogin("su-once");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    String customerKey = customerKey(session);
    String token = stepUp.stepUp(session, device, StepUpAction.PAYMENT_METHOD_REGISTER, null);

    registerCard(session, "bln_once_1", customerKey, token).andExpect(status().isCreated());
    expectError(registerCard(session, "bln_once_2", customerKey, token), 403, "PASSKEY403_3");

    assertThat(cardCount(session)).isEqualTo(1);
  }

  @Test
  void 헤더가_없으면_재확인을_요구하고_형식이_틀리면_거절한다() throws Exception {
    Session session = stepUp.verifiedLogin("su-header");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);
    String customerKey = customerKey(session);

    expectError(registerCard(session, "bln_header", customerKey, null), 403, "PASSKEY403_2");
    expectError(registerCard(session, "bln_header", customerKey, " "), 403, "PASSKEY403_2");
    expectError(registerCard(session, "bln_header", customerKey, "abc"), 403, "PASSKEY403_3");
    // 형식은 맞지만 발급한 적 없는 토큰
    expectError(
        registerCard(session, "bln_header", customerKey, "a".repeat(43)), 403, "PASSKEY403_3");
    expectError(removeCard(session, 1L, null), 403, "PASSKEY403_2");

    assertThat(cardCount(session)).isZero();
  }

  @Test
  void 다른_동작이나_다른_대상으로_받은_토큰은_쓸_수_없고_그때도_소모된다() throws Exception {
    Session session = stepUp.verifiedLogin("su-mismatch");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    String customerKey = customerKey(session);
    long cardId =
        registeredCardId(
            session,
            "bln_mismatch",
            customerKey,
            stepUp.stepUp(session, device, StepUpAction.PAYMENT_METHOD_REGISTER, null));

    // 탈퇴하려고 받은 토큰으로 카드를 등록한다
    String withdrawToken = stepUp.stepUp(session, device, StepUpAction.USER_WITHDRAW, null);
    expectError(
        registerCard(session, "bln_mismatch_2", customerKey, withdrawToken), 403, "PASSKEY403_3");
    // 틀린 요청에 쓴 토큰은 원래 동작에도 다시 쓸 수 없다
    expectError(withdraw(session, withdrawToken), 403, "PASSKEY403_3");

    // 다른 카드를 지우려고 받은 토큰
    String otherTarget =
        stepUp.stepUp(
            session, device, StepUpAction.PAYMENT_METHOD_DELETE, String.valueOf(cardId + 1));
    expectError(removeCard(session, cardId, otherTarget), 403, "PASSKEY403_3");
    // 카드 등록 토큰으로 카드를 지운다
    expectError(
        removeCard(
            session,
            cardId,
            stepUp.stepUp(session, device, StepUpAction.PAYMENT_METHOD_REGISTER, null)),
        403,
        "PASSKEY403_3");

    me(session).andExpect(status().isOk());
    assertThat(cardCount(session)).isEqualTo(1);

    removeCard(
            session,
            cardId,
            stepUp.stepUp(
                session, device, StepUpAction.PAYMENT_METHOD_DELETE, String.valueOf(cardId)))
        .andExpect(status().isOk());
    assertThat(cardCount(session)).isZero();
  }

  @Test
  void 다른_사용자나_다시_로그인한_세션에서는_토큰을_쓸_수_없다() throws Exception {
    Session owner = stepUp.verifiedLogin("su-owner");
    Session other = stepUp.verifiedLogin("su-other");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(owner, device, null);
    stepUp.registerPasskey(other, new PasskeyTestAuthenticator(), null);

    // 남의 토큰
    String stolen = stepUp.stepUp(owner, device, StepUpAction.USER_WITHDRAW, null);
    expectError(withdraw(other, stolen), 403, "PASSKEY403_3");
    me(other).andExpect(status().isOk());

    // 같은 사용자의 다른 로그인 세션. 같은 초에 로그인해 auth_time이 같아도 세션 식별자가 다르다.
    String token = stepUp.stepUp(owner, device, StepUpAction.USER_WITHDRAW, null);
    Session relogin = stepUp.verifiedLogin("su-owner");
    assertThat(relogin.authTime()).isEqualTo(owner.authTime());
    assertThat(relogin.sessionId()).isNotEqualTo(owner.sessionId());
    expectError(withdraw(relogin, token), 403, "PASSKEY403_3");
    me(relogin).andExpect(status().isOk());

    // 재확인을 시작한 세션과 끝내는 세션이 달라도 안 된다
    String options = content(stepUp.stepUpOptions(owner, StepUpAction.USER_WITHDRAW, null));
    expectError(stepUp.stepUpVerify(relogin, device.assertWith(options)), 400, "PASSKEY400_1");
  }

  @Test
  void 토큰이나_challenge가_만료되면_쓸_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("su-expired");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);

    String token = stepUp.stepUp(session, device, StepUpAction.USER_WITHDRAW, null);
    assertThat(redisTemplate.delete(tokenKey(token))).isTrue();
    expectError(withdraw(session, token), 403, "PASSKEY403_3");

    String options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    assertThat(redisTemplate.delete("passkey:stepup-challenge:" + session.userId())).isTrue();
    expectError(stepUp.stepUpVerify(session, device.assertWith(options)), 400, "PASSKEY400_1");

    me(session).andExpect(status().isOk());
  }

  @Test
  void 본문_검증에서_걸린_요청은_토큰을_소모하지_않는다() throws Exception {
    Session session = stepUp.verifiedLogin("su-body");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    String customerKey = customerKey(session);
    String token = stepUp.stepUp(session, device, StepUpAction.PAYMENT_METHOD_REGISTER, null);

    expectError(
        mockMvc.perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .header(StepUpTestSupport.HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"\"}")),
        400,
        "COMMON400_1");

    registerCard(session, "bln_body", customerKey, token).andExpect(status().isCreated());
  }

  @Test
  void 업무_검증에서_실패한_요청은_토큰을_소모한다() throws Exception {
    Session session = stepUp.verifiedLogin("su-business");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    String token = stepUp.stepUp(session, device, StepUpAction.PAYMENT_METHOD_DELETE, "999999");

    expectError(removeCard(session, 999_999L, token), 404, "PAYMENT404_2");
    expectError(removeCard(session, 999_999L, token), 403, "PASSKEY403_3");
  }

  @Test
  void 재확인_challenge는_한_번만_쓰고_검증에_실패한_응답은_거절한다() throws Exception {
    Session session = stepUp.verifiedLogin("su-challenge");
    Session other = stepUp.verifiedLogin("su-challenge-other");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    PasskeyTestAuthenticator othersDevice = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    long othersPasskey = stepUp.registerPasskey(other, othersDevice, null);

    // 같은 응답을 두 번 보낸다
    String options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    String assertion = device.assertWith(options);
    stepUp.stepUpVerify(session, assertion).andExpect(status().isOk());
    expectError(stepUp.stepUpVerify(session, assertion), 400, "PASSKEY400_1");

    // 남의 패스키로 서명한 응답
    options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectError(
        stepUp.stepUpVerify(session, othersDevice.assertWith(options, credentialId(othersPasskey))),
        400,
        "PASSKEY400_2");
    // 실패해도 challenge는 사라진다
    expectError(stepUp.stepUpVerify(session, device.assertWith(options)), 400, "PASSKEY400_1");

    // 서명이 base64url이 아니다
    options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectError(
        stepUp.stepUpVerify(session, withSignature(device.assertWith(options), "@@@")),
        400,
        "PASSKEY400_2");

    // 다른 origin(피싱 사이트)에서 만든 응답, 사용자 확인 없이 만든 응답
    options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectError(
        stepUp.stepUpVerify(
            session, device.withOrigin("https://evil.example.com").assertWith(options)),
        400,
        "PASSKEY400_2");
    options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectError(
        stepUp.stepUpVerify(session, device.withoutUserVerification().assertWith(options)),
        400,
        "PASSKEY400_2");

    // 형식이 틀린 요청은 challenge를 소모하지 않는다
    options = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectError(
        stepUp.stepUpVerify(session, "{\"id\":\"abc\",\"rawId\":\"abc\",\"type\":\"public-key\"}"),
        400,
        "PASSKEY400_2");
    stepUp.stepUpVerify(session, device.assertWith(options)).andExpect(status().isOk());
  }

  @Test
  void 동작과_대상이_맞지_않는_재확인_요청은_400() throws Exception {
    Session session = stepUp.verifiedLogin("su-validation");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);

    expectError(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, "1"), 400, "COMMON400");
    expectError(
        stepUp.stepUpOptions(session, StepUpAction.PAYMENT_METHOD_DELETE, null), 400, "COMMON400");
    expectError(
        stepUp.stepUpOptions(session, StepUpAction.PAYMENT_METHOD_DELETE, "abc"),
        400,
        "COMMON400_1");
    expectError(
        mockMvc.perform(
            post("/step-up/options")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")),
        400,
        "COMMON400_1");
    expectError(
        mockMvc.perform(
            post("/step-up/verify")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")),
        400,
        "COMMON400_1");
    expectError(
        mockMvc.perform(
            post("/step-up/options")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"USER_WITHDRAW\"}")),
        401,
        "COMMON401");
  }

  @Test
  void 패스키가_없는_사용자는_방금_검증된_로그인이면_탈퇴할_수_있다() throws Exception {
    Session session = stepUp.verifiedLogin("su-no-passkey-withdraw");
    clock.advance(Duration.ofMinutes(10));

    withdraw(session, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isSuccess").value(true));

    assertThat(withdrawn(session)).isTrue();
    me(session).andExpect(status().isUnauthorized());
  }

  @Test
  void 패스키가_없는_사용자도_로그인한_지_10분이_지나면_탈퇴할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("su-no-passkey-late");
    clock.advance(Duration.ofMinutes(11));

    expectError(withdraw(session, null), 403, "PASSKEY403_6");

    assertThat(withdrawn(session)).isFalse();
    me(session).andExpect(status().isOk());
  }

  @Test
  void 패스키가_없는_사용자도_같은_초에_이미_쓴_ID_토큰으로_다시_로그인한_세션에서는_탈퇴할_수_없다() throws Exception {
    GoogleAuthClientResDTO.IdToken idToken =
        new GoogleAuthClientResDTO.IdToken(
            "su-no-passkey-replay",
            "su-no-passkey-replay@example.com",
            true,
            "여행자",
            null,
            clock.instant(),
            "token-su-no-passkey-replay");

    Session verified = stepUp.login(idToken);
    // 시계를 돌리지 않는다. 가로챈 ID 토큰을 같은 초에 다시 보내면 두 세션의 auth_time이 같다.
    Session replayed = stepUp.login(idToken);
    assertThat(replayed.userId()).isEqualTo(verified.userId());
    assertThat(replayed.authTime()).isEqualTo(verified.authTime());
    assertThat(replayed.sessionId()).isNotEqualTo(verified.sessionId());

    expectError(withdraw(replayed, null), 403, "PASSKEY403_6");
    assertThat(withdrawn(verified)).isFalse();
    me(replayed).andExpect(status().isOk());

    // 검증된 세션의 자격은 그대로다
    withdraw(verified, null).andExpect(status().isOk());
    assertThat(withdrawn(verified)).isTrue();
  }

  @Test
  void 패스키가_없는_사용자도_검증되지_않은_세션에서는_탈퇴할_수_없다() throws Exception {
    Session unverified =
        stepUp.login(
            new GoogleAuthClientResDTO.IdToken(
                "su-no-passkey-unverified",
                "su-no-passkey-unverified@example.com",
                true,
                "여행자",
                null));
    expectError(withdraw(unverified, null), 403, "PASSKEY403_6");
    assertThat(withdrawn(unverified)).isFalse();

    // 표식이 만료된 세션
    Session expired = stepUp.verifiedLogin("su-no-passkey-expired");
    redisTemplate.delete("auth:recent-login:" + expired.userId());
    expectError(withdraw(expired, null), 403, "PASSKEY403_6");
    assertThat(withdrawn(expired)).isFalse();

    // 검증된 로그인을 다시 하면 이전 세션은 자격을 잃는다
    Session old = stepUp.verifiedLogin("su-no-passkey-old");
    clock.advance(Duration.ofSeconds(1));
    stepUp.verifiedLogin("su-no-passkey-old");
    expectError(withdraw(old, null), 403, "PASSKEY403_6");
    assertThat(withdrawn(old)).isFalse();

    // 패스키가 없는데 헤더를 보내면 토큰 검사로 흘러 거절된다
    Session withHeader = stepUp.verifiedLogin("su-no-passkey-header");
    expectError(withdraw(withHeader, "a".repeat(43)), 403, "PASSKEY403_3");
    assertThat(withdrawn(withHeader)).isFalse();
  }

  @Test
  void 패스키가_있는_사용자는_방금_로그인했어도_재확인_없이_탈퇴할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("su-passkey-no-header");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);

    expectError(withdraw(session, null), 403, "PASSKEY403_2");

    assertThat(withdrawn(session)).isFalse();
    me(session).andExpect(status().isOk());
  }

  @Test
  void 패스키가_없는_사용자의_결제수단_변경은_방금_로그인했어도_패스키_등록을_요구한다() throws Exception {
    Session session = stepUp.verifiedLogin("su-no-passkey-card");
    String customerKey = customerKey(session);

    expectError(registerCard(session, "bln_no_passkey", customerKey, null), 403, "PASSKEY403_1");
    expectError(removeCard(session, 1L, null), 403, "PASSKEY403_1");

    assertThat(cardCount(session)).isZero();
  }

  private ResultActions me(Session session) throws Exception {
    return mockMvc.perform(get("/users/me").header("Authorization", session.bearer()));
  }

  private ResultActions withdraw(Session session, @Nullable String token) throws Exception {
    return mockMvc.perform(
        withToken(delete("/users/me").header("Authorization", session.bearer()), token));
  }

  private String customerKey(Session session) throws Exception {
    return JsonPath.read(
        content(mockMvc.perform(get("/payment-methods").header("Authorization", session.bearer()))),
        "$.result.customerKey");
  }

  private ResultActions registerCard(
      Session session, String authKey, String customerKey, @Nullable String token)
      throws Exception {
    return mockMvc.perform(
        withToken(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"authKey\":\"" + authKey + "\",\"customerKey\":\"" + customerKey + "\"}"),
            token));
  }

  private long registeredCardId(Session session, String authKey, String customerKey, String token)
      throws Exception {
    Number id =
        JsonPath.read(
            registerCard(session, authKey, customerKey, token)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.result.paymentMethodId");
    return id.longValue();
  }

  private ResultActions removeCard(Session session, long paymentMethodId, @Nullable String token)
      throws Exception {
    return mockMvc.perform(
        withToken(
            delete("/payment-methods/{id}", paymentMethodId)
                .header("Authorization", session.bearer()),
            token));
  }

  private static MockHttpServletRequestBuilder withToken(
      MockHttpServletRequestBuilder request, @Nullable String token) {
    return token == null ? request : request.header(StepUpTestSupport.HEADER, token);
  }

  private static String content(ResultActions result) throws Exception {
    return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  }

  private static void expectError(ResultActions result, int httpStatus, String code)
      throws Exception {
    result
        .andExpect(status().is(httpStatus))
        .andExpect(jsonPath("$.isSuccess").value(false))
        .andExpect(jsonPath("$.code").value(code));
  }

  private static String withSignature(String credentialJson, String signature) {
    ObjectNode credential = (ObjectNode) JsonMapper.builder().build().readTree(credentialJson);
    ((ObjectNode) credential.get("response")).put("signature", signature);
    return credential.toString();
  }

  /** Redis에서 재확인 토큰을 찾는 키. 토큰의 SHA-256 해시로 만든다. */
  private static String tokenKey(String token) throws Exception {
    return "passkey:stepup-token:"
        + HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
  }

  private boolean withdrawn(Session session) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select withdrawn_at is not null from users where id = ?",
            Boolean.class,
            session.userId()));
  }

  private int cardCount(Session session) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from payment_methods where user_id = ? and status = 'ACTIVE'",
            Integer.class,
            session.userId());
    return count == null ? 0 : count;
  }

  private String credentialId(long passkeyId) {
    return jdbc.queryForObject(
        "select credential_id from passkey_credentials where id = ?", String.class, passkeyId);
  }
}
