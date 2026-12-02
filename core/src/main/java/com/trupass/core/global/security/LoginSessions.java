package com.trupass.core.global.security;

import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * 지금 요청이 속한 로그인 세션. access token의 {@code sid}(세션 식별자) · {@code auth_time}(세션 시작 시각) 클레임에서 읽는다.
 *
 * <p>"같은 세션인가"는 {@link #id()}로만 가린다. {@code auth_time}은 초 단위라서 같은 초에 만든 두 세션이 같은 값을 갖는다. 시각은 "세션이
 * 얼마나 오래됐는가"를 잴 때만 쓴다.
 */
public final class LoginSessions {
  private static final int ID_BYTES = 16;
  private static final SecureRandom RANDOM = new SecureRandom();

  private LoginSessions() {}

  /** 새 세션 식별자. 난수 16바이트의 패딩 없는 base64url(22자)이다. 로그인할 때마다 하나 만든다. */
  public static String newId() {
    byte[] bytes = new byte[ID_BYTES];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /**
   * 지금 요청의 access token이 속한 세션의 식별자({@code sid}). 로그인마다 새로 만들고, 재발급해도 바뀌지 않는다.
   *
   * <p>클레임이 없는 토큰(이 클레임을 넣기 전에 발급한 토큰)이면 {@code COMMON401_1}이다. FE가 토큰을 재발급받으면 클레임이 생긴다.
   */
  public static String id() {
    if (claim(JwtTokenProvider.SESSION_ID_CLAIM) instanceof String sessionId
        && !sessionId.isBlank()) {
      return sessionId;
    }
    throw new GeneralException(GeneralErrorCode.INVALID_TOKEN);
  }

  /**
   * 지금 요청의 access token이 속한 세션의 시작 시각({@code auth_time}). 재발급해도 바뀌지 않는다.
   *
   * <p>클레임이 없는 토큰(이 클레임을 넣기 전에 발급한 토큰)이면 {@code COMMON401_1}이다. FE가 토큰을 재발급받으면 클레임이 생긴다.
   */
  public static Instant startedAt() {
    Object authTime = claim(JwtTokenProvider.AUTH_TIME_CLAIM);
    if (authTime instanceof Number seconds) {
      return Instant.ofEpochSecond(seconds.longValue());
    }
    if (authTime instanceof Instant instant) {
      return instant;
    }
    throw new GeneralException(GeneralErrorCode.INVALID_TOKEN);
  }

  private static @Nullable Object claim(String name) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
      return jwt.getClaims().get(name);
    }
    return null;
  }
}
