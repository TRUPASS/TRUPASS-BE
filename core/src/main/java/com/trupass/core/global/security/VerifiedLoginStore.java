package com.trupass.core.global.security;

import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * "검증된 최근 로그인"을 Redis에 적는다. 방금 발급된 Google ID 토큰을 처음 제출해서 만든 세션만 검증된 것으로 치고, 사용자마다 가장 최근의 검증된 세션 하나만
 * 기억한다. 패스키가 없는 사용자의 첫 패스키 등록과 탈퇴가 이 표식을 본다.
 *
 * <ul>
 *   <li>{@code auth:google-token-used:{tokenId}} = {@code 1}. 같은 ID 토큰을 다시 보낸 로그인을 가려낸다. TTL은
 *       {@code login-token-max-age}의 두 배다(그보다 오래된 토큰은 발급 시각 검사에서 먼저 걸린다).
 *   <li>{@code auth:recent-login:{userId}} = 검증된 세션의 식별자(access token의 {@code sid}). TTL은 {@code
 *       recent-login-window}다.
 * </ul>
 *
 * <p>표식에는 세션 시작 시각이 아니라 세션 식별자를 적는다. 시각은 초 단위라서, 이미 쓴 ID 토큰을 같은 초에 다시 보내 만든 세션이 검증된 세션과 같은 값을 갖는다.
 *
 * <p>쓰는 쪽은 로그인을 막지 않으려고 열고(fail-open: Redis 장애 때 로그인은 그대로 되고 표식만 남지 않는다), 읽는 쪽(첫 패스키 등록)은
 * 닫는다({@link #verifiedSessionId}가 예외를 그대로 던지고, 부르는 쪽이 요청을 거절한다). 표식을 못 읽었다고 통과시키면 검증되지 않은 세션이 패스키를
 * 등록할 수 있다.
 */
@Component
public class VerifiedLoginStore {
  private static final Logger log = LoggerFactory.getLogger(VerifiedLoginStore.class);
  private static final String TOKEN_USED_PREFIX = "auth:google-token-used:";
  private static final String RECENT_LOGIN_PREFIX = "auth:recent-login:";

  private final StringRedisTemplate redis;
  private final Duration tokenUsedTtl;
  private final Duration recentLoginTtl;

  public VerifiedLoginStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.tokenUsedTtl = properties.passkey().loginTokenMaxAge().multipliedBy(2);
    this.recentLoginTtl = properties.passkey().recentLoginWindow();
  }

  /** 이 ID 토큰이 처음 제출된 것이면 true. 이미 썼거나 Redis에 쓰지 못하면 false다. */
  public boolean claimToken(String tokenId) {
    try {
      boolean first =
          Boolean.TRUE.equals(
              redis.opsForValue().setIfAbsent(tokenUsedKey(tokenId), "1", tokenUsedTtl));
      if (!first) {
        log.warn("이미 로그인에 쓴 Google ID 토큰이 다시 왔다. 이 세션은 검증된 최근 로그인으로 치지 않는다.");
      }
      return first;
    } catch (DataAccessException e) {
      log.warn("Google ID 토큰 사용 기록을 Redis에 쓰지 못했다. 이 세션은 검증된 최근 로그인으로 치지 않는다.", e);
      return false;
    }
  }

  /** 이 사용자의 가장 최근 검증된 세션을 바꿔 적는다. Redis 장애는 삼킨다(로그인은 계속된다). */
  public void markVerified(Long userId, String sessionId) {
    try {
      redis.opsForValue().set(recentLoginKey(userId), sessionId, recentLoginTtl);
    } catch (DataAccessException e) {
      log.warn("검증된 최근 로그인 표식을 Redis에 쓰지 못했다. userId={}", userId, e);
    }
  }

  /**
   * 이 사용자의 가장 최근 검증된 세션의 식별자. 없으면 비어 있다.
   *
   * @throws DataAccessException Redis를 읽지 못했을 때. 삼키지 않는다(부르는 쪽이 닫는다)
   */
  public Optional<String> verifiedSessionId(Long userId) {
    return Optional.ofNullable(redis.opsForValue().get(recentLoginKey(userId)))
        .filter(value -> !value.isBlank());
  }

  static String tokenUsedKey(String tokenId) {
    return TOKEN_USED_PREFIX + tokenId;
  }

  static String recentLoginKey(Long userId) {
    return RECENT_LOGIN_PREFIX + userId;
  }
}
