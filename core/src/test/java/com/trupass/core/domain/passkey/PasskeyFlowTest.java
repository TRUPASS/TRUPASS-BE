package com.trupass.core.domain.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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

/**
 * 패스키 등록 · 목록 · 삭제. Google 검증만 가짜로 바꾸고 실제 DB · Redis와 가짜 인증기({@link PasskeyTestAuthenticator})로
 * 등록부터 서명까지 실제 API를 탄다. 시각은 {@link MutableClock}으로 옮긴다(Redis TTL은 실제 시간이라 만료는 키를 지워 재현한다).
 */
@SpringBootTest(properties = "trupass.passkey.reset.mail-required=true")
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class PasskeyFlowTest {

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
  void 검증된_로그인_직후에는_첫_패스키를_등록하고_목록에서_본다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-first");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    list(session).andExpect(status().isOk()).andExpect(jsonPath("$.result.passkeys").isEmpty());

    String options =
        stepUp
            .registrationOptions(session, null)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("COMMON200"))
            .andExpect(jsonPath("$.result.publicKey.rp.id").value("localhost"))
            .andExpect(jsonPath("$.result.publicKey.rp.name").value("Trupass"))
            .andExpect(jsonPath("$.result.publicKey.user.id").isString())
            .andExpect(jsonPath("$.result.publicKey.user.name").value("pk-first@example.com"))
            .andExpect(jsonPath("$.result.publicKey.challenge").isString())
            .andExpect(jsonPath("$.result.publicKey.pubKeyCredParams[0].alg").value(-7))
            .andExpect(jsonPath("$.result.publicKey.excludeCredentials").isEmpty())
            .andExpect(
                jsonPath("$.result.publicKey.authenticatorSelection.userVerification")
                    .value("required"))
            .andExpect(jsonPath("$.result.publicKey.attestation").value("none"))
            .andExpect(jsonPath("$.result.expiresIn").value(300))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String registered =
        stepUp
            .registrationVerify(session, device.register(options))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.isSuccess").value(true))
            .andExpect(jsonPath("$.code").value("COMMON201"))
            .andExpect(jsonPath("$.result.passkeyId").isNumber())
            .andExpect(jsonPath("$.result.createdAt").value(ClockOverride.T0.toString()))
            .andExpect(jsonPath("$.result.lastUsedAt").isEmpty())
            .andExpect(jsonPath("$.result.transports").isArray())
            .andExpect(jsonPath("$.result.backedUp").isBoolean())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Number passkeyId = JsonPath.read(registered, "$.result.passkeyId");

    list(session)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passkeys.length()").value(1))
        .andExpect(jsonPath("$.result.passkeys[0].passkeyId").value(passkeyId.intValue()))
        .andExpect(jsonPath("$.result.passkeys[0].lastUsedAt").isEmpty())
        // 공개키와 credential id는 주지 않는다
        .andExpect(jsonPath("$.result.passkeys[0].credentialId").doesNotExist())
        .andExpect(jsonPath("$.result.passkeys[0].attestedCredentialData").doesNotExist())
        .andExpect(jsonPath("$.result.passkeys[0].userHandle").doesNotExist());
  }

  @Test
  void 등록할_때_보낸_기기_이름은_앞뒤_공백을_지워_저장하고_목록에_준다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-name");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String options = content(stepUp.registrationOptions(session, null));

    stepUp
        .registrationVerify(session, device.register(options), "  Mac · Chrome ")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.deviceName").value("Mac · Chrome"));
    list(session).andExpect(jsonPath("$.result.passkeys[0].deviceName").value("Mac · Chrome"));
  }

  @Test
  void 기기_이름을_보내지_않거나_비우면_null로_등록된다() throws Exception {
    Session without = stepUp.verifiedLogin("pk-name-none");
    stepUp.registerPasskey(without, new PasskeyTestAuthenticator(), null);
    Session blank = stepUp.verifiedLogin("pk-name-blank");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String options = content(stepUp.registrationOptions(blank, null));
    stepUp
        .registrationVerify(blank, device.register(options), "   ")
        .andExpect(status().isCreated());

    for (Session session : List.of(without, blank)) {
      list(session)
          .andExpect(jsonPath("$.result.passkeys.length()").value(1))
          .andExpect(jsonPath("$.result.passkeys[0].deviceName").value(nullValue()));
    }
  }

  @Test
  void 기기_이름이_100자를_넘거나_제어_문자가_있으면_거절하고_challenge는_소모하지_않는다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-name-invalid");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String credential = device.register(content(stepUp.registrationOptions(session, null)));

    for (String invalid :
        List.of(
            "가".repeat(101),
            "Mac\\nChrome",
            "Mac\\u0085Chrome",
            "Mac\\n",
            "\\tMac",
            "\\n",
            " \\t ")) {
      stepUp
          .registrationVerify(session, credential, invalid)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("COMMON400_1"))
          .andExpect(jsonPath("$.result.deviceName").isNotEmpty());
    }

    stepUp
        .registrationVerify(session, credential, "가".repeat(100))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.deviceName").value("가".repeat(100)));
  }

  @Test
  void 메일이_실제로_나가지_않는_서버에서는_초기화를_요청할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-reset-closed");
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);

    mockMvc
        .perform(get("/passkeys/reset").header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.available").value(false))
        .andExpect(jsonPath("$.result.status").value("NONE"));
    expectError(
        mockMvc.perform(post("/passkeys/reset").header("Authorization", session.bearer())),
        503,
        "PASSKEY503_3");
  }

  @Test
  void 로그인한_지_10분이_지나면_첫_패스키를_등록할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-late");

    clock.advance(Duration.ofMinutes(10));
    stepUp.registrationOptions(session, null).andExpect(status().isOk());

    clock.advance(Duration.ofMinutes(1));
    expectError(stepUp.registrationOptions(session, null), 403, "PASSKEY403_4");
  }

  @Test
  void 이미_쓴_ID_토큰으로_다시_로그인한_세션은_첫_패스키를_등록할_수_없다() throws Exception {
    GoogleAuthClientResDTO.IdToken idToken = idToken("pk-replay", clock.instant(), "token-replay");

    Session first = stepUp.login(idToken);
    clock.advance(Duration.ofSeconds(1));
    // 가로챈 ID 토큰을 다시 보낸다. 로그인은 그대로 된다.
    Session replayed = stepUp.login(idToken);

    assertThat(replayed.userId()).isEqualTo(first.userId());
    me(replayed).andExpect(status().isOk());
    expectError(stepUp.registrationOptions(replayed, null), 403, "PASSKEY403_4");
    // 먼저 로그인한 세션의 자격은 그대로다
    stepUp.registrationOptions(first, null).andExpect(status().isOk());
  }

  @Test
  void 같은_초에_이미_쓴_ID_토큰으로_다시_로그인한_세션도_첫_패스키를_등록할_수_없다() throws Exception {
    GoogleAuthClientResDTO.IdToken idToken =
        idToken("pk-replay-same-second", clock.instant(), "token-replay-same-second");

    Session verified = stepUp.login(idToken);
    // 시계를 돌리지 않는다. 가로챈 ID 토큰을 같은 초에 다시 보내면 두 세션의 auth_time이 같다.
    Session replayed = stepUp.login(idToken);
    // 발급된 지 오래된 ID 토큰으로 같은 초에 한 로그인도 마찬가지다.
    Session stale =
        stepUp.login(
            idToken(
                "pk-replay-same-second",
                clock.instant().minus(Duration.ofMinutes(6)),
                "token-stale-same-second"));

    assertThat(replayed.userId()).isEqualTo(verified.userId());
    assertThat(replayed.authTime()).isEqualTo(verified.authTime());
    assertThat(stale.authTime()).isEqualTo(verified.authTime());
    // 세션은 시각이 아니라 로그인마다 새로 만든 식별자로 가려진다
    assertThat(List.of(verified.sessionId(), replayed.sessionId(), stale.sessionId()))
        .doesNotHaveDuplicates();
    assertThat(redisTemplate.opsForValue().get("auth:recent-login:" + verified.userId()))
        .isEqualTo(verified.sessionId());

    me(replayed).andExpect(status().isOk());
    expectError(stepUp.registrationOptions(replayed, null), 403, "PASSKEY403_4");
    expectError(stepUp.registrationOptions(stale, null), 403, "PASSKEY403_4");
    // 재발급해도 검증되지 않은 세션은 그대로다
    expectError(stepUp.registrationOptions(refreshed(replayed), null), 403, "PASSKEY403_4");

    // 검증된 세션의 자격은 그대로다. 그 세션이 받은 challenge를 같은 초의 다른 세션이 끝낼 수는 없다.
    String options = content(stepUp.registrationOptions(verified, null).andExpect(status().isOk()));
    expectError(
        stepUp.registrationVerify(replayed, new PasskeyTestAuthenticator().register(options)),
        400,
        "PASSKEY400_1");
    assertThat(passkeyCount(verified.userId())).isZero();

    // 검증된 세션은 재발급한 토큰으로도 첫 패스키를 등록한다
    stepUp.registerPasskey(refreshed(verified), new PasskeyTestAuthenticator(), null);
    assertThat(passkeyCount(verified.userId())).isEqualTo(1);
  }

  @Test
  void 발급된_지_5분이_넘었거나_발급_시각이_미래인_ID_토큰의_세션은_첫_패스키를_등록할_수_없다() throws Exception {
    Session stale =
        stepUp.login(
            idToken("pk-stale", clock.instant().minus(Duration.ofMinutes(6)), "token-stale"));
    Session future =
        stepUp.login(
            idToken("pk-future", clock.instant().plus(Duration.ofMinutes(2)), "token-future"));
    Session edge =
        stepUp.login(
            idToken("pk-edge", clock.instant().minus(Duration.ofMinutes(5)), "token-edge"));

    me(stale).andExpect(status().isOk());
    expectError(stepUp.registrationOptions(stale, null), 403, "PASSKEY403_4");
    expectError(stepUp.registrationOptions(future, null), 403, "PASSKEY403_4");
    // 딱 5분 전에 발급된 토큰까지는 받는다
    stepUp.registrationOptions(edge, null).andExpect(status().isOk());
  }

  @Test
  void 발급_시각과_토큰_식별자를_모르는_로그인의_세션은_첫_패스키를_등록할_수_없다() throws Exception {
    Session session =
        stepUp.login(
            new GoogleAuthClientResDTO.IdToken(
                "pk-unknown", "pk-unknown@example.com", true, "여행자", null));

    me(session).andExpect(status().isOk());
    expectError(stepUp.registrationOptions(session, null), 403, "PASSKEY403_4");
  }

  @Test
  void 검증된_로그인을_다시_하면_이전_세션은_첫_등록_자격을_잃는다() throws Exception {
    Session a = stepUp.verifiedLogin("pk-two-sessions");
    clock.advance(Duration.ofSeconds(1));
    Session b = stepUp.verifiedLogin("pk-two-sessions");

    expectError(stepUp.registrationOptions(a, null), 403, "PASSKEY403_4");
    stepUp.registrationOptions(b, null).andExpect(status().isOk());
  }

  @Test
  void 검증된_로그인_표식이_만료되면_첫_패스키를_등록할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-mark-expired");
    String key = "auth:recent-login:" + session.userId();
    assertThat(redisTemplate.opsForValue().get(key)).isEqualTo(session.sessionId());

    redisTemplate.delete(key);

    expectError(stepUp.registrationOptions(session, null), 403, "PASSKEY403_4");
  }

  @Test
  void 두_번째_패스키는_기존_패스키로_재확인해야_등록한다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-second");
    PasskeyTestAuthenticator first = new PasskeyTestAuthenticator();
    PasskeyTestAuthenticator second = new PasskeyTestAuthenticator();
    long p1 = stepUp.registerPasskey(session, first, null);
    String firstHandle = userHandle(p1);

    // 패스키가 생기면 검증된 최근 로그인만으로는 더 등록할 수 없다
    expectError(stepUp.registrationOptions(session, null), 403, "PASSKEY403_2");
    // 다른 동작으로 받은 토큰도 안 된다
    expectError(
        stepUp.registrationOptions(
            session, stepUp.stepUp(session, first, StepUpAction.USER_WITHDRAW, null)),
        403,
        "PASSKEY403_3");

    String token = stepUp.stepUp(session, first, StepUpAction.PASSKEY_REGISTER, null);
    String options =
        stepUp
            .registrationOptions(session, token)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.publicKey.excludeCredentials.length()").value(1))
            .andExpect(
                jsonPath("$.result.publicKey.excludeCredentials[0].id").value(credentialId(p1)))
            // 한 사용자의 패스키는 같은 user handle을 쓴다
            .andExpect(jsonPath("$.result.publicKey.user.id").value(firstHandle))
            .andReturn()
            .getResponse()
            .getContentAsString();
    stepUp.registrationVerify(session, second.register(options)).andExpect(status().isCreated());

    list(session)
        .andExpect(jsonPath("$.result.passkeys.length()").value(2))
        .andExpect(jsonPath("$.result.passkeys[0].passkeyId").value((int) p1))
        // 재확인에 쓴 패스키에는 사용 시각이 남는다
        .andExpect(jsonPath("$.result.passkeys[0].lastUsedAt").value(ClockOverride.T0.toString()))
        .andExpect(jsonPath("$.result.passkeys[1].lastUsedAt").isEmpty());
    // 재확인 토큰은 한 번만 쓸 수 있다
    expectError(stepUp.registrationOptions(session, token), 403, "PASSKEY403_3");
  }

  @Test
  void 이미_등록한_패스키는_다시_등록할_수_없고_등록_challenge는_한_번만_쓴다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-duplicate");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String firstOptions = content(stepUp.registrationOptions(session, null));
    String credential = device.register(firstOptions);
    stepUp.registrationVerify(session, credential).andExpect(status().isCreated());

    // 같은 응답을 다시 보내면 challenge가 이미 없다
    expectError(stepUp.registrationVerify(session, credential), 400, "PASSKEY400_1");

    // 새 challenge에 같은 credential을 실어 보내면 중복이다
    String token = stepUp.stepUp(session, device, StepUpAction.PASSKEY_REGISTER, null);
    String secondOptions = content(stepUp.registrationOptions(session, token));
    expectError(
        stepUp.registrationVerify(session, device.replayRegistration(credential, secondOptions)),
        409,
        "PASSKEY409_1");
    assertThat(passkeyCount(session.userId())).isEqualTo(1);
  }

  @Test
  void 다른_사용자가_등록한_패스키도_다시_등록할_수_없다() throws Exception {
    Session owner = stepUp.verifiedLogin("pk-duplicate-owner");
    Session other = stepUp.verifiedLogin("pk-duplicate-other");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String credential = device.register(content(stepUp.registrationOptions(owner, null)));
    stepUp.registrationVerify(owner, credential).andExpect(status().isCreated());

    String options = content(stepUp.registrationOptions(other, null));
    expectError(
        stepUp.registrationVerify(other, device.replayRegistration(credential, options)),
        409,
        "PASSKEY409_1");
    assertThat(passkeyCount(other.userId())).isZero();
  }

  @Test
  void 형식이_틀린_등록_요청은_challenge를_소모하지_않고_검증에_실패한_요청은_소모한다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-malformed");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    String options = content(stepUp.registrationOptions(session, null));

    // response가 없다: 500이 아니라 400이고 challenge는 남는다
    expectError(
        stepUp.registrationVerify(
            session, "{\"id\":\"abc\",\"rawId\":\"abc\",\"type\":\"public-key\"}"),
        400,
        "PASSKEY400_2");
    expectError(stepUp.registrationVerify(session, "\"text\""), 400, "PASSKEY400_2");
    // credential 키가 아예 없으면 본문 검증에서 걸린다
    expectError(
        mockMvc.perform(
            post("/passkeys/registration/verify")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")),
        400,
        "COMMON400_1");
    stepUp.registrationVerify(session, device.register(options)).andExpect(status().isCreated());

    // 다른 origin(피싱 사이트)에서 만든 응답: 검증 실패이고 challenge는 사라진다
    Session other = stepUp.verifiedLogin("pk-phishing");
    String otherOptions = content(stepUp.registrationOptions(other, null));
    expectError(
        stepUp.registrationVerify(
            other,
            new PasskeyTestAuthenticator()
                .withOrigin("https://evil.example.com")
                .register(otherOptions)),
        400,
        "PASSKEY400_2");
    expectError(
        stepUp.registrationVerify(other, new PasskeyTestAuthenticator().register(otherOptions)),
        400,
        "PASSKEY400_1");
    assertThat(passkeyCount(other.userId())).isZero();
  }

  @Test
  void 사용자_확인_없이_만든_패스키와_다른_세션에서_받은_challenge는_거절한다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-no-uv");
    expectError(
        stepUp.registrationVerify(
            session,
            new PasskeyTestAuthenticator()
                .withoutUserVerification()
                .register(content(stepUp.registrationOptions(session, null)))),
        400,
        "PASSKEY400_2");

    // 등록을 시작한 세션과 끝내는 세션이 다르다
    String options = content(stepUp.registrationOptions(session, null));
    clock.advance(Duration.ofSeconds(1));
    Session relogin = stepUp.verifiedLogin("pk-no-uv");
    expectError(
        stepUp.registrationVerify(relogin, new PasskeyTestAuthenticator().register(options)),
        400,
        "PASSKEY400_1");
    assertThat(passkeyCount(session.userId())).isZero();
  }

  @Test
  void 패스키_삭제에는_그_패스키를_대상으로_한_재확인_토큰이_필요하다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-delete");
    PasskeyTestAuthenticator first = new PasskeyTestAuthenticator();
    PasskeyTestAuthenticator second = new PasskeyTestAuthenticator();
    long p1 = stepUp.registerPasskey(session, first, null);
    long p2 =
        stepUp.registerPasskey(
            session, second, stepUp.stepUp(session, first, StepUpAction.PASSKEY_REGISTER, null));

    expectError(deletePasskey(session, p2, null), 403, "PASSKEY403_2");
    // 다른 패스키를 지우려고 받은 토큰
    expectError(
        deletePasskey(
            session,
            p1,
            stepUp.stepUp(session, first, StepUpAction.PASSKEY_DELETE, String.valueOf(p2))),
        403,
        "PASSKEY403_3");
    // 다른 동작으로 받은 토큰
    expectError(
        deletePasskey(session, p2, stepUp.stepUp(session, first, StepUpAction.USER_WITHDRAW, null)),
        403,
        "PASSKEY403_3");
    assertThat(passkeyCount(session.userId())).isEqualTo(2);

    deletePasskey(
            session,
            p2,
            stepUp.stepUp(session, first, StepUpAction.PASSKEY_DELETE, String.valueOf(p2)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isSuccess").value(true))
        .andExpect(jsonPath("$.code").value("COMMON200"));

    list(session)
        .andExpect(jsonPath("$.result.passkeys.length()").value(1))
        .andExpect(jsonPath("$.result.passkeys[0].passkeyId").value((int) p1));
  }

  @Test
  void 남의_패스키는_삭제할_수_없다() throws Exception {
    Session me = stepUp.verifiedLogin("pk-delete-me");
    Session other = stepUp.verifiedLogin("pk-delete-other");
    PasskeyTestAuthenticator mine = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(me, mine, null);
    long others = stepUp.registerPasskey(other, new PasskeyTestAuthenticator(), null);

    // 재확인을 시작할 때 걸린다
    expectError(
        stepUp.stepUpOptions(me, StepUpAction.PASSKEY_DELETE, String.valueOf(others)),
        404,
        "PASSKEY404_1");
    // 토큰이 있어도 지워지지 않는다
    expectError(
        deletePasskey(
            me, others, stepUp.tokenFor(me, StepUpAction.PASSKEY_DELETE, String.valueOf(others))),
        404,
        "PASSKEY404_1");
    assertThat(passkeyCount(other.userId())).isEqualTo(1);
  }

  @Test
  void 새로_등록한_패스키로는_72시간_동안_먼저_등록한_패스키의_삭제를_승인할_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-approve");
    PasskeyTestAuthenticator first = new PasskeyTestAuthenticator();
    PasskeyTestAuthenticator second = new PasskeyTestAuthenticator();
    long p1 = stepUp.registerPasskey(session, first, null);
    long p2 =
        stepUp.registerPasskey(
            session, second, stepUp.stepUp(session, first, StepUpAction.PASSKEY_REGISTER, null));
    String c1 = credentialId(p1);
    String c2 = credentialId(p2);

    // P2로 P1 삭제 승인: 옵션의 목록에 P2가 없고, 목록을 무시하고 P2로 서명해 보내도 거절한다
    String deleteFirst =
        stepUp
            .stepUpOptions(session, StepUpAction.PASSKEY_DELETE, String.valueOf(p1))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.publicKey.allowCredentials.length()").value(1))
            .andExpect(jsonPath("$.result.publicKey.allowCredentials[0].id").value(c1))
            .andReturn()
            .getResponse()
            .getContentAsString();
    stepUp
        .stepUpVerify(session, second.assertWith(deleteFirst, c2))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_5"))
        .andExpect(jsonPath("$.result").doesNotExist());

    // P1로 P2 삭제 승인, P2로 P2 자신의 삭제 승인은 된다
    String deleteSecond =
        stepUp
            .stepUpOptions(session, StepUpAction.PASSKEY_DELETE, String.valueOf(p2))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.publicKey.allowCredentials.length()").value(2))
            .andReturn()
            .getResponse()
            .getContentAsString();
    stepUp.stepUpVerify(session, first.assertWith(deleteSecond)).andExpect(status().isOk());
    stepUp.stepUp(session, second, StepUpAction.PASSKEY_DELETE, String.valueOf(p2));

    // 없는 패스키
    expectError(
        stepUp.stepUpOptions(session, StepUpAction.PASSKEY_DELETE, "999999999"),
        404,
        "PASSKEY404_1");

    // 72시간이 지나면 P2로도 P1 삭제를 승인할 수 있다(세션은 끝났으니 다시 로그인한다)
    clock.advance(Duration.ofHours(72));
    Session later = stepUp.verifiedLogin("pk-approve");
    stepUp
        .stepUpOptions(later, StepUpAction.PASSKEY_DELETE, String.valueOf(p1))
        .andExpect(jsonPath("$.result.publicKey.allowCredentials.length()").value(2));
    deletePasskey(
            later,
            p1,
            stepUp.stepUp(later, second, StepUpAction.PASSKEY_DELETE, String.valueOf(p1)))
        .andExpect(status().isOk());
    list(later)
        .andExpect(jsonPath("$.result.passkeys.length()").value(1))
        .andExpect(jsonPath("$.result.passkeys[0].passkeyId").value((int) p2));
  }

  @Test
  void 삭제된_패스키로_받아_둔_재확인_토큰은_쓸_수_없다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-orphan-token");
    PasskeyTestAuthenticator first = new PasskeyTestAuthenticator();
    PasskeyTestAuthenticator second = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, first, null);
    long p2 =
        stepUp.registerPasskey(
            session, second, stepUp.stepUp(session, first, StepUpAction.PASSKEY_REGISTER, null));

    // P2로 탈퇴 토큰을 받아 두고, 그 P2를 P1로 승인해 지운다
    String withdrawToken = stepUp.stepUp(session, second, StepUpAction.USER_WITHDRAW, null);
    deletePasskey(
            session,
            p2,
            stepUp.stepUp(session, first, StepUpAction.PASSKEY_DELETE, String.valueOf(p2)))
        .andExpect(status().isOk());

    expectError(withdraw(session, withdrawToken), 403, "PASSKEY403_3");
    me(session).andExpect(status().isOk());
    assertThat(passkeyCount(session.userId())).isEqualTo(1);
  }

  @Test
  void 패스키를_삭제하면_진행_중이던_등록과_재확인_challenge를_버린다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-discard");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    long p1 = stepUp.registerPasskey(session, device, null);
    String regKey = "passkey:reg-challenge:" + session.userId();
    String stepUpKey = "passkey:stepup-challenge:" + session.userId();

    stepUp
        .registrationOptions(
            session, stepUp.stepUp(session, device, StepUpAction.PASSKEY_REGISTER, null))
        .andExpect(status().isOk());
    String pending = content(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    assertThat(redisTemplate.hasKey(regKey)).isTrue();
    assertThat(redisTemplate.hasKey(stepUpKey)).isTrue();

    deletePasskey(
            session, p1, stepUp.tokenFor(session, StepUpAction.PASSKEY_DELETE, String.valueOf(p1)))
        .andExpect(status().isOk());

    assertThat(redisTemplate.hasKey(regKey)).isFalse();
    assertThat(redisTemplate.hasKey(stepUpKey)).isFalse();
    expectError(stepUp.stepUpVerify(session, device.assertWith(pending)), 400, "PASSKEY400_1");
  }

  @Test
  void 마지막_패스키를_삭제하면_민감_동작은_패스키_등록을_요구한다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-last");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    long p1 = stepUp.registerPasskey(session, device, null);

    deletePasskey(
            session,
            p1,
            stepUp.stepUp(session, device, StepUpAction.PASSKEY_DELETE, String.valueOf(p1)))
        .andExpect(status().isOk());

    list(session).andExpect(jsonPath("$.result.passkeys").isEmpty());
    expectError(
        mockMvc.perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"bln_last\",\"customerKey\":\"tp_cus_x\"}")),
        403,
        "PASSKEY403_1");
    expectError(
        mockMvc.perform(
            delete("/payment-methods/{id}", 1L).header("Authorization", session.bearer())),
        403,
        "PASSKEY403_1");
    expectError(deletePasskey(session, p1, null), 403, "PASSKEY403_1");
    expectError(
        stepUp.stepUpOptions(session, StepUpAction.PAYMENT_METHOD_REGISTER, null),
        403,
        "PASSKEY403_1");
    // 지워진 패스키로는 더 재확인할 수 없다
    assertThat(passkeyCount(session.userId())).isZero();
  }

  @Test
  void 탈퇴하면_패스키와_진행_중이던_challenge를_모두_지운다() throws Exception {
    Session session = stepUp.verifiedLogin("pk-withdraw");
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    stepUp
        .registrationOptions(
            session, stepUp.stepUp(session, device, StepUpAction.PASSKEY_REGISTER, null))
        .andExpect(status().isOk());
    String token = stepUp.stepUp(session, device, StepUpAction.USER_WITHDRAW, null);
    stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null).andExpect(status().isOk());
    assertThat(redisTemplate.hasKey("passkey:reg-challenge:" + session.userId())).isTrue();
    assertThat(redisTemplate.hasKey("passkey:stepup-challenge:" + session.userId())).isTrue();

    withdraw(session, token).andExpect(status().isOk());

    assertThat(passkeyCount(session.userId())).isZero();
    assertThat(redisTemplate.hasKey("passkey:reg-challenge:" + session.userId())).isFalse();
    assertThat(redisTemplate.hasKey("passkey:stepup-challenge:" + session.userId())).isFalse();
    me(session).andExpect(status().isUnauthorized());
  }

  @Test
  void 토큰이_없으면_401() throws Exception {
    expectError(mockMvc.perform(get("/passkeys")), 401, "COMMON401");
    expectError(mockMvc.perform(post("/passkeys/registration/options")), 401, "COMMON401");
    expectError(mockMvc.perform(delete("/passkeys/{id}", 1L)), 401, "COMMON401");
  }

  private GoogleAuthClientResDTO.IdToken idToken(String sub, Instant issuedAt, String tokenId) {
    return new GoogleAuthClientResDTO.IdToken(
        sub, sub + "@example.com", true, "여행자", null, issuedAt, tokenId + "-" + UUID.randomUUID());
  }

  /** {@code POST /auth/refresh}로 토큰을 재발급받은 같은 세션. */
  private Session refreshed(Session session) throws Exception {
    String body =
        content(
            mockMvc
                .perform(
                    post("/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
                .andExpect(status().isOk()));
    String accessToken = JsonPath.read(body, "$.result.accessToken");
    return new Session(
        session.userId(),
        accessToken,
        JsonPath.read(body, "$.result.refreshToken"),
        StepUpTestSupport.authTimeOf(accessToken),
        StepUpTestSupport.sessionIdOf(accessToken));
  }

  private ResultActions me(Session session) throws Exception {
    return mockMvc.perform(get("/users/me").header("Authorization", session.bearer()));
  }

  private ResultActions list(Session session) throws Exception {
    return mockMvc.perform(get("/passkeys").header("Authorization", session.bearer()));
  }

  private ResultActions deletePasskey(Session session, long passkeyId, @Nullable String token)
      throws Exception {
    return mockMvc.perform(
        withToken(
            delete("/passkeys/{id}", passkeyId).header("Authorization", session.bearer()), token));
  }

  private ResultActions withdraw(Session session, @Nullable String token) throws Exception {
    return mockMvc.perform(
        withToken(delete("/users/me").header("Authorization", session.bearer()), token));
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

  private int passkeyCount(Long userId) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from passkey_credentials where user_id = ?", Integer.class, userId);
    return count == null ? 0 : count;
  }

  private String credentialId(long passkeyId) {
    return jdbc.queryForObject(
        "select credential_id from passkey_credentials where id = ?", String.class, passkeyId);
  }

  private String userHandle(long passkeyId) {
    return jdbc.queryForObject(
        "select user_handle from passkey_credentials where id = ?", String.class, passkeyId);
  }
}
