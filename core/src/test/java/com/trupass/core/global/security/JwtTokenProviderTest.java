package com.trupass.core.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.Jwt;

class JwtTokenProviderTest {
  private static final String SECRET = "a".repeat(32);
  private static final String DEV_SECRET = "d".repeat(32);
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

  private static TrupassProperties.Jwt jwt(String secret, String localDevSecret) {
    return new TrupassProperties.Jwt(
        secret,
        localDevSecret,
        "trupass",
        Duration.ofMinutes(30),
        Duration.ofHours(3),
        Duration.ofHours(12));
  }

  @Test
  void secret이_있으면_그_값을_쓴다() {
    assertThat(JwtTokenProvider.effectiveSecret(jwt(SECRET, DEV_SECRET))).isEqualTo(SECRET);
  }

  @Test
  void secret이_없거나_빈_값이면_개발용_키를_쓴다() {
    assertThat(JwtTokenProvider.effectiveSecret(jwt(null, DEV_SECRET))).isEqualTo(DEV_SECRET);
    assertThat(JwtTokenProvider.effectiveSecret(jwt("", DEV_SECRET))).isEqualTo(DEV_SECRET);
    assertThat(JwtTokenProvider.effectiveSecret(jwt("  ", DEV_SECRET))).isEqualTo(DEV_SECRET);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrupassProperties.class)
  static class PropertiesConfig {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(PropertiesConfig.class)
          .withBean(Clock.class, Clock::systemUTC)
          .withBean(AccessTokenRevocationStore.class, () -> mock(AccessTokenRevocationStore.class))
          .withBean(JwtTokenProvider.class);

  @Test
  void 환경_변수가_빈_값이어도_개발용_키가_있으면_뜬다() {
    runner
        .withPropertyValues(
            "trupass.auth.jwt.secret=", "trupass.auth.jwt.local-dev-secret=" + DEV_SECRET)
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void 운영처럼_개발용_키가_없으면_secret_없이는_뜨지_않는다() {
    runner
        .withPropertyValues("trupass.auth.jwt.secret=")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void secret이_32바이트보다_짧으면_거부한다() {
    assertThatThrownBy(() -> provider(jwt("short", null), Clock.systemUTC()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void access_token은_access_token_ttl만큼_가고_세션_시작_시각과_세션_식별자를_담는다() {
    JwtTokenProvider provider = provider(jwt(SECRET, null), Clock.fixed(NOW, ZoneOffset.UTC));
    Instant sessionStartedAt = NOW.minus(Duration.ofHours(2));

    Jwt token =
        provider
            .decoder()
            .decode(provider.createAccessToken(7L, NOW, sessionStartedAt, "session-a"));

    assertThat(token.getSubject()).isEqualTo("7");
    assertThat(token.getIssuedAt()).isEqualTo(NOW);
    assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
    assertThat(token.<Long>getClaim("auth_time")).isEqualTo(sessionStartedAt.getEpochSecond());
    assertThat(token.<String>getClaim("sid")).isEqualTo("session-a");
  }

  @Test
  void 세션이_access_token_ttl보다_적게_남았으면_만료를_세션_끝에_맞춘다() {
    JwtTokenProvider provider = provider(jwt(SECRET, null), Clock.fixed(NOW, ZoneOffset.UTC));
    // 세션(12시간)이 10분 남았다
    Instant sessionStartedAt = NOW.minus(Duration.ofHours(12)).plus(Duration.ofMinutes(10));

    Jwt token =
        provider
            .decoder()
            .decode(provider.createAccessToken(7L, NOW, sessionStartedAt, "session-a"));

    assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));
    assertThat(token.getExpiresAt()).isEqualTo(sessionStartedAt.plus(Duration.ofHours(12)));
  }

  private static JwtTokenProvider provider(TrupassProperties.Jwt jwt, Clock clock) {
    return new JwtTokenProvider(
        new TrupassProperties(
            null,
            null,
            null,
            null,
            null,
            new TrupassProperties.Auth(null, jwt),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null),
        clock,
        mock(AccessTokenRevocationStore.class));
  }
}
