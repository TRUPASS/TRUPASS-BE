package com.trupass.core.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
 * 세션 수명 제한(#55)을 실제 DB로 확인한다. 기본 설정(access token 30분, 미사용 만료 3시간, 절대 만료 12시간) 그대로 두고 {@link Clock}만
 * 옮긴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(ClockOverride.class)
class SessionLifetimeTest {

  private static final Instant T0 = ClockOverride.T0;
  private static final long ACCESS_TTL = Duration.ofMinutes(30).toSeconds();
  private static final long IDLE_TTL = Duration.ofHours(3).toSeconds();
  private static final Duration SESSION_MAX_AGE = Duration.ofHours(12);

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
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired StringRedisTemplate redisTemplate;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @BeforeEach
  void resetClock() {
    clock.set(T0);
  }

  @Test
  void 로그인_응답은_실제_남은_시간을_주고_access_token에_auth_time이_들어간다() throws Exception {
    String login = loginAs("session-login");

    assertThat(seconds(login, "$.result.tokens.accessTokenExpiresIn")).isEqualTo(ACCESS_TTL);
    assertThat(seconds(login, "$.result.tokens.refreshTokenExpiresIn")).isEqualTo(IDLE_TTL);
    assertThat(seconds(login, "$.result.tokens.sessionExpiresIn"))
        .isEqualTo(SESSION_MAX_AGE.toSeconds());

    String claims = claims(JsonPath.read(login, "$.result.tokens.accessToken"));
    assertThat(seconds(claims, "$.auth_time")).isEqualTo(T0.getEpochSecond());
    assertThat(seconds(claims, "$.iat")).isEqualTo(T0.getEpochSecond());
    assertThat(seconds(claims, "$.exp")).isEqualTo(T0.getEpochSecond() + ACCESS_TTL);
  }

  @Test
  void 세션_식별자는_로그인마다_다르고_재발급해도_그대로다() throws Exception {
    String login = loginAs("session-id");
    // 같은 초에 한 다른 로그인. auth_time은 같지만 세션 식별자는 다르다.
    String otherLogin = loginAs("session-id");
    long userId = userId(login);
    String sessionId = sessionId(JsonPath.read(login, "$.result.tokens.accessToken"));
    String otherSessionId = sessionId(JsonPath.read(otherLogin, "$.result.tokens.accessToken"));

    assertThat(sessionId).matches("^[A-Za-z0-9_-]{22}$").isNotEqualTo(otherSessionId);
    assertThat(
            seconds(
                claims(JsonPath.read(otherLogin, "$.result.tokens.accessToken")), "$.auth_time"))
        .isEqualTo(T0.getEpochSecond());

    String refreshToken = JsonPath.read(login, "$.result.tokens.refreshToken");
    for (int hours = 2; hours <= 4; hours += 2) {
      clock.set(T0.plus(Duration.ofHours(hours)));
      String refreshed = ok(refresh(refreshToken));
      assertThat(sessionId(JsonPath.read(refreshed, "$.result.accessToken"))).isEqualTo(sessionId);
      refreshToken = JsonPath.read(refreshed, "$.result.refreshToken");
    }
    assertThat(count("user_id = ? and session_id = ?", userId, sessionId)).isEqualTo(3);
    assertThat(count("user_id = ? and session_id = ?", userId, otherSessionId)).isEqualTo(1);
  }

  @Test
  void 세션_식별자가_없는_옛_토큰은_재발급할_때_식별자를_받아_이어_간다() throws Exception {
    String login = loginAs("session-legacy-id");
    long userId = userId(login);
    assertThat(
            jdbcTemplate.update(
                "update refresh_tokens set session_id = null where user_id = ?", userId))
        .isEqualTo(1);

    clock.set(T0.plus(Duration.ofHours(1)));
    String refreshed = ok(refresh(JsonPath.read(login, "$.result.tokens.refreshToken")));
    String sessionId = sessionId(JsonPath.read(refreshed, "$.result.accessToken"));
    // 로그인 때 받은 식별자는 DB에 없었으므로 이어받을 수 없다. 새로 만든 값이다.
    assertThat(sessionId)
        .matches("^[A-Za-z0-9_-]{22}$")
        .isNotEqualTo(sessionId(JsonPath.read(login, "$.result.tokens.accessToken")));

    clock.set(T0.plus(Duration.ofHours(2)));
    String again = ok(refresh(JsonPath.read(refreshed, "$.result.refreshToken")));
    assertThat(sessionId(JsonPath.read(again, "$.result.accessToken"))).isEqualTo(sessionId);
    assertThat(count("user_id = ? and session_id = ?", userId, sessionId)).isEqualTo(2);
  }

  @Test
  void 재발급을_계속해도_세션_끝은_미뤄지지_않는다() throws Exception {
    String login = loginAs("session-rotate");
    long userId = userId(login);
    String refreshToken = JsonPath.read(login, "$.result.tokens.refreshToken");

    // 2시간마다 재발급한다. 미사용 만료(3시간)에는 걸리지 않고, 세션 남은 시간만 줄어든다.
    for (int hours = 2; hours <= 8; hours += 2) {
      clock.set(T0.plus(Duration.ofHours(hours)));
      String refreshed = ok(refresh(refreshToken));
      assertThat(seconds(refreshed, "$.result.sessionExpiresIn"))
          .isEqualTo(SESSION_MAX_AGE.minusHours(hours).toSeconds());
      assertThat(seconds(refreshed, "$.result.refreshTokenExpiresIn")).isEqualTo(IDLE_TTL);
      assertThat(seconds(refreshed, "$.result.accessTokenExpiresIn")).isEqualTo(ACCESS_TTL);
      refreshToken = JsonPath.read(refreshed, "$.result.refreshToken");
    }

    // 세션이 2시간 남으면 refresh token 수명도 세션 끝에서 잘린다
    clock.set(T0.plus(Duration.ofHours(10)));
    String nearEnd = ok(refresh(refreshToken));
    assertThat(seconds(nearEnd, "$.result.sessionExpiresIn")).isEqualTo(7200);
    assertThat(seconds(nearEnd, "$.result.refreshTokenExpiresIn")).isEqualTo(7200);
    assertThat(seconds(nearEnd, "$.result.accessTokenExpiresIn")).isEqualTo(ACCESS_TTL);

    // 교체된 모든 토큰이 로그인 시각을 세션 시작으로 갖고, 만료가 세션 끝을 넘지 않는다
    Timestamp sessionEnd = Timestamp.from(T0.plus(SESSION_MAX_AGE));
    assertThat(count("user_id = ?", userId)).isEqualTo(6);
    assertThat(count("user_id = ? and session_started_at = ?", userId, Timestamp.from(T0)))
        .isEqualTo(6);
    assertThat(count("user_id = ? and expires_at > ?", userId, sessionEnd)).isZero();
  }

  @Test
  void access_token_만료는_세션_끝을_넘지_않는다() throws Exception {
    String refreshToken =
        JsonPath.read(loginAs("session-access-exp"), "$.result.tokens.refreshToken");
    refreshToken = rotateEveryTwoHoursUntil(refreshToken, 10);

    // 세션이 10분 남았을 때 재발급하면 access token도 10분짜리다
    clock.set(T0.plus(SESSION_MAX_AGE).minus(Duration.ofMinutes(10)));
    String refreshed = ok(refresh(refreshToken));
    assertThat(seconds(refreshed, "$.result.accessTokenExpiresIn")).isEqualTo(600);
    assertThat(seconds(refreshed, "$.result.refreshTokenExpiresIn")).isEqualTo(600);
    assertThat(seconds(refreshed, "$.result.sessionExpiresIn")).isEqualTo(600);

    String accessToken = JsonPath.read(refreshed, "$.result.accessToken");
    String claims = claims(accessToken);
    assertThat(seconds(claims, "$.exp")).isEqualTo(T0.plus(SESSION_MAX_AGE).getEpochSecond());
    assertThat(seconds(claims, "$.auth_time")).isEqualTo(T0.getEpochSecond());

    me(accessToken).andExpect(status().isOk());

    // 세션이 끝나면 access token도 통과하지 못한다(검증기의 시계 오차 허용 60초를 넘긴 뒤)
    clock.set(T0.plus(SESSION_MAX_AGE).plus(Duration.ofSeconds(61)));
    me(accessToken)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401_1"));
  }

  @Test
  void 세션_절대_만료가_지나면_재발급을_거절한다() throws Exception {
    String refreshToken =
        JsonPath.read(loginAs("session-absolute"), "$.result.tokens.refreshToken");
    refreshToken = rotateEveryTwoHoursUntil(refreshToken, 10);

    // 마지막 재발급 뒤 2시간이라 미사용 만료는 아니다. 로그인한 지 12시간이 지나서 끝난다.
    clock.set(T0.plus(SESSION_MAX_AGE));
    refresh(refreshToken)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_4"));
  }

  @Test
  void 세션이_60초_미만_남으면_재발급하지_않는다() throws Exception {
    String refreshToken =
        JsonPath.read(loginAs("session-rotation-floor"), "$.result.tokens.refreshToken");
    refreshToken = rotateEveryTwoHoursUntil(refreshToken, 10);

    // 정확히 60초 남았으면 재발급한다
    clock.set(T0.plus(SESSION_MAX_AGE).minusSeconds(60));
    String refreshed = ok(refresh(refreshToken));
    assertThat(seconds(refreshed, "$.result.sessionExpiresIn")).isEqualTo(60);
    assertThat(seconds(refreshed, "$.result.accessTokenExpiresIn")).isEqualTo(60);
    assertThat(seconds(refreshed, "$.result.refreshTokenExpiresIn")).isEqualTo(60);

    // 59초 남았으면 세션 만료다
    clock.set(T0.plus(SESSION_MAX_AGE).minusSeconds(59));
    refresh(JsonPath.read(refreshed, "$.result.refreshToken"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_4"));
  }

  @Test
  void 미사용_만료_직전까지는_재발급되고_지나면_거절한다() throws Exception {
    String first = JsonPath.read(loginAs("session-idle"), "$.result.tokens.refreshToken");

    clock.set(T0.plus(Duration.ofHours(3)).minusSeconds(1));
    String second = JsonPath.read(ok(refresh(first)), "$.result.refreshToken");

    // 마지막 재발급 뒤 정확히 3시간. 세션은 6시간 넘게 남았지만 미사용 만료다.
    clock.advance(Duration.ofHours(3));
    refresh(second)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_4"));
  }

  @Test
  void 만료된_토큰을_다시_보내도_재사용으로_보지_않고_다른_기기는_그대로다() throws Exception {
    String deviceA = loginAs("session-expired-retry");
    long userId = userId(deviceA);
    String expiredRefreshToken = JsonPath.read(deviceA, "$.result.tokens.refreshToken");

    // 다른 기기는 2시간 45분 뒤에 로그인해서, A가 미사용 만료된 시점에도 access token까지 살아 있다
    clock.set(T0.plus(Duration.ofMinutes(165)));
    String deviceB = loginAs("session-expired-retry");
    String aliveAccessToken = JsonPath.read(deviceB, "$.result.tokens.accessToken");
    String aliveRefreshToken = JsonPath.read(deviceB, "$.result.tokens.refreshToken");

    clock.set(T0.plus(Duration.ofHours(3)).plusSeconds(1));
    for (int attempt = 0; attempt < 3; attempt++) {
      refresh(expiredRefreshToken)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("AUTH401_4"));
    }

    // 만료로 거절한 토큰은 폐기하지 않았고, 사용자 전체 폐기도 일어나지 않았다
    assertThat(count("user_id = ? and revoked_at is not null", userId)).isZero();
    assertThat(redisTemplate.hasKey("auth:revoked-before:" + userId)).isFalse();
    me(aliveAccessToken).andExpect(status().isOk());
    refresh(aliveRefreshToken).andExpect(status().isOk());
  }

  @Test
  void 이미_쓴_토큰의_재사용은_여전히_AUTH401_3이고_모든_토큰을_폐기한다() throws Exception {
    String deviceA = loginAs("session-reuse");
    long userId = userId(deviceA);
    String usedRefreshToken = JsonPath.read(deviceA, "$.result.tokens.refreshToken");
    String otherRefreshToken =
        JsonPath.read(loginAs("session-reuse"), "$.result.tokens.refreshToken");

    refresh(usedRefreshToken).andExpect(status().isOk());
    refresh(usedRefreshToken)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_3"));

    assertThat(count("user_id = ? and revoked_at is null", userId)).isZero();
    assertThat(redisTemplate.hasKey("auth:revoked-before:" + userId)).isTrue();
    refresh(otherRefreshToken)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_3"));

    // 폐기된 토큰은 수명이 다 지난 뒤에 와도 만료(AUTH401_4)가 아니라 재사용이다
    clock.set(T0.plus(SESSION_MAX_AGE).plus(Duration.ofHours(1)));
    refresh(usedRefreshToken)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_3"));
  }

  @Test
  void 세션_시작_시각이_없는_옛_토큰은_발급_시각을_세션_시작으로_본다() throws Exception {
    String login = loginAs("session-legacy");
    long userId = userId(login);
    makeLegacy(userId);

    clock.set(T0.plus(Duration.ofHours(2)));
    String refreshed = ok(refresh(JsonPath.read(login, "$.result.tokens.refreshToken")));

    // 옛 토큰의 발급 시각(T0)부터 12시간을 잰다. 새 토큰은 그 시각을 세션 시작으로 저장한다.
    assertThat(seconds(refreshed, "$.result.sessionExpiresIn"))
        .isEqualTo(SESSION_MAX_AGE.minusHours(2).toSeconds());
    assertThat(seconds(claims(JsonPath.read(refreshed, "$.result.accessToken")), "$.auth_time"))
        .isEqualTo(T0.getEpochSecond());
    assertThat(
            count(
                "user_id = ? and revoked_at is null and session_started_at = ?",
                userId,
                Timestamp.from(T0)))
        .isEqualTo(1);
  }

  @Test
  void 만료가_14일_뒤로_저장된_옛_토큰도_새_한도를_따른다() throws Exception {
    String login = loginAs("session-legacy-idle");
    long userId = userId(login);
    makeLegacy(userId);

    // expires_at은 14일 뒤지만 지금 설정(3시간)으로 다시 계산해 미사용 만료로 본다
    clock.set(T0.plus(Duration.ofHours(3)));
    refresh(JsonPath.read(login, "$.result.tokens.refreshToken"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH401_4"));
    assertThat(count("user_id = ? and revoked_at is not null", userId)).isZero();
  }

  /** 이 기능이 나가기 전에 발급된 행처럼 만든다: 세션 시작 시각이 없고 만료가 발급 14일 뒤다. */
  private void makeLegacy(long userId) {
    int updated =
        jdbcTemplate.update(
            "update refresh_tokens set session_started_at = null,"
                + " expires_at = created_at + interval '14 days' where user_id = ?",
            userId);
    assertThat(updated).isEqualTo(1);
  }

  /** T0에 로그인한 세션을 2시간마다 재발급해 {@code untilHours}시간째까지 이어 간다. 마지막에 받은 refresh token을 돌려준다. */
  private String rotateEveryTwoHoursUntil(String refreshToken, int untilHours) throws Exception {
    String current = refreshToken;
    for (int hours = 2; hours <= untilHours; hours += 2) {
      clock.set(T0.plus(Duration.ofHours(hours)));
      current = JsonPath.read(ok(refresh(current)), "$.result.refreshToken");
    }
    return current;
  }

  private long count(String where, Object... args) {
    Long count =
        jdbcTemplate.queryForObject(
            "select count(*) from refresh_tokens where " + where, Long.class, args);
    return count == null ? 0 : count;
  }

  private static long userId(String loginResponse) {
    return seconds(loginResponse, "$.result.user.userId");
  }

  /** access token의 세션 식별자({@code sid}). */
  private static String sessionId(String accessToken) {
    return JsonPath.read(claims(accessToken), "$.sid");
  }

  private static long seconds(String json, String path) {
    return ((Number) JsonPath.read(json, path)).longValue();
  }

  /** JWT payload(JSON). 서명 검증은 서버가 하고, 여기서는 claim 값만 읽는다. */
  private static String claims(String accessToken) {
    return new String(
        Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]), StandardCharsets.UTF_8);
  }

  private static String ok(ResultActions result) throws Exception {
    return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  }

  private String loginAs(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    return ok(
        mockMvc.perform(
            post("/auth/google")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"idToken\":\"" + sub + "\"}")));
  }

  private ResultActions me(String accessToken) throws Exception {
    return mockMvc.perform(get("/users/me").header("Authorization", "Bearer " + accessToken));
  }

  private ResultActions refresh(String refreshToken) throws Exception {
    return mockMvc.perform(
        post("/auth/refresh")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"refreshToken\":\"" + refreshToken + "\"}"));
  }
}
