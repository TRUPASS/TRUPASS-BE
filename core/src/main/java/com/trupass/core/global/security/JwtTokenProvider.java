package com.trupass.core.global.security;

import com.trupass.core.global.config.TrupassProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/**
 * Trupass access token(JWT, HS256) 발급·검증. {@code sub}가 사용자 ID다.
 *
 * <p>검증은 서명·만료·발급자에 더해, 로그아웃 등으로 폐기된 토큰인지를 Redis 기준 시각으로 확인한다({@link RevokedBeforeValidator}).
 *
 * <p>서명 키는 {@code trupass.auth.jwt.secret}(환경 변수 {@code TRUPASS_JWT_SECRET})이고 32바이트 이상이어야 한다.
 */
@Component
public class JwtTokenProvider {
  private static final int MIN_SECRET_BYTES = 32;

  /** 세션 시작 시각(epoch 초). OpenID Connect의 {@code auth_time}과 같은 뜻이다. */
  static final String AUTH_TIME_CLAIM = "auth_time";

  /** 세션 식별자. 로그인마다 새로 만드는 무작위 값이고, OpenID Connect의 {@code sid}와 같은 뜻이다. */
  static final String SESSION_ID_CLAIM = "sid";

  private final JwtEncoder encoder;
  private final NimbusJwtDecoder decoder;
  private final TrupassProperties.Jwt jwtProperties;

  public JwtTokenProvider(
      TrupassProperties properties, Clock clock, AccessTokenRevocationStore revocationStore) {
    this.jwtProperties = properties.auth().jwt();
    SecretKey key = secretKey(effectiveSecret(jwtProperties));
    this.encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
    this.decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    JwtTimestampValidator timestampValidator = new JwtTimestampValidator();
    timestampValidator.setClock(clock);
    // 만료 → 발급자 → 폐기 순. 기본값은 앞이 실패해도 끝까지 돌기 때문에 failOnError로 멈추게 해서,
    // 만료됐거나 다른 발급자의 토큰이면 Redis까지 가지 않게 한다.
    DelegatingOAuth2TokenValidator<Jwt> validator =
        new DelegatingOAuth2TokenValidator<>(
            timestampValidator,
            new JwtIssuerValidator(jwtProperties.issuer()),
            new RevokedBeforeValidator(revocationStore));
    validator.setFailOnError(true);
    this.decoder.setJwtValidator(validator);
  }

  /** {@code TRUPASS_JWT_SECRET}이 비어 있으면 local 프로필의 개발용 키를 쓴다. prod에는 개발용 키가 없다. */
  static String effectiveSecret(TrupassProperties.Jwt jwt) {
    if (jwt.secret() != null && !jwt.secret().isBlank()) {
      return jwt.secret();
    }
    return jwt.localDevSecret();
  }

  private static SecretKey secretKey(String secret) {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
      throw new IllegalStateException(
          "trupass.auth.jwt.secret(TRUPASS_JWT_SECRET)은 32바이트 이상이어야 합니다. 예: openssl rand -base64 48");
    }
    return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  /**
   * access token을 만든다. 만료({@code exp})는 {@code now + access-token-ttl}과 세션 끝 중 이른 쪽이라 세션 끝을 넘지 않는다.
   * {@code auth_time}에는 세션이 시작된(로그인한) 시각을 epoch 초로, {@code sid}에는 세션 식별자를 넣는다.
   *
   * @param now 발급 시각({@code iat}). refresh token과 같은 시각을 쓰도록 부르는 쪽이 넘긴다.
   * @param sessionId 로그인할 때 만든 세션 식별자({@link LoginSessions#newId()}). 재발급은 이전 토큰의 값을 이어받는다.
   */
  public String createAccessToken(
      Long userId, Instant now, Instant sessionStartedAt, String sessionId) {
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(jwtProperties.issuer())
            .subject(String.valueOf(userId))
            .issuedAt(now)
            .expiresAt(jwtProperties.accessTokenExpiresAt(now, sessionStartedAt))
            .claim(AUTH_TIME_CLAIM, sessionStartedAt.getEpochSecond())
            .claim(SESSION_ID_CLAIM, sessionId)
            .build();
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
  }

  /** Spring Security resource server가 {@code Authorization: Bearer} 토큰을 검증할 때 쓴다. */
  public JwtDecoder decoder() {
    return decoder;
  }
}
