package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 세션 수명 설정({@code trupass.auth.jwt.*})이 실제로 묶이는 방식대로 기본값과 기동 시 검증을 본다(#55). */
class JwtPropertiesTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

  @Test
  void 값이_없으면_미사용_만료_3시간_절대_만료_12시간이다() {
    TrupassProperties.Jwt jwt = jwt(Map.of());

    assertThat(jwt.refreshTokenTtl()).isEqualTo(Duration.ofHours(3));
    assertThat(jwt.sessionMaxAge()).isEqualTo(Duration.ofHours(12));
  }

  @Test
  void 설정값으로_바꿀_수_있다() {
    TrupassProperties.Jwt jwt =
        jwt(
            Map.of(
                "trupass.auth.jwt.refresh-token-ttl", "45m",
                "trupass.auth.jwt.session-max-age", "8h"));

    assertThat(jwt.refreshTokenTtl()).isEqualTo(Duration.ofMinutes(45));
    assertThat(jwt.sessionMaxAge()).isEqualTo(Duration.ofHours(8));
  }

  @Test
  void 미사용_만료가_0_이하면_뜨지_않는다() {
    assertBindFails(
        "trupass.auth.jwt.refresh-token-ttl", "0s", "refresh-token-ttl must be positive");
    assertBindFails(
        "trupass.auth.jwt.refresh-token-ttl", "-1h", "refresh-token-ttl must be positive");
  }

  @Test
  void 절대_만료가_0_이하면_뜨지_않는다() {
    assertBindFails("trupass.auth.jwt.session-max-age", "0s", "session-max-age must be positive");
    assertBindFails("trupass.auth.jwt.session-max-age", "-12h", "session-max-age must be positive");
  }

  @Test
  void 절대_만료는_회전_하한_60초보다_길어야_한다() {
    assertBindFails("trupass.auth.jwt.session-max-age", "60s", "must be longer than 60s");
    assertBindFails("trupass.auth.jwt.session-max-age", "30s", "must be longer than 60s");

    assertThat(jwt(Map.of("trupass.auth.jwt.session-max-age", "61s")).sessionMaxAge())
        .isEqualTo(Duration.ofSeconds(61));
  }

  @Test
  void 만료_시각은_세션_끝을_넘지_않는다() {
    TrupassProperties.Jwt jwt = jwt(Map.of());

    // 방금 로그인한 세션: 각자의 수명대로
    assertThat(jwt.sessionExpiresAt(NOW)).isEqualTo(NOW.plus(Duration.ofHours(12)));
    assertThat(jwt.accessTokenExpiresAt(NOW, NOW)).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
    assertThat(jwt.refreshTokenExpiresAt(NOW, NOW)).isEqualTo(NOW.plus(Duration.ofHours(3)));

    // 10분 남은 세션: 둘 다 세션 끝에서 잘린다
    Instant sessionStartedAt = NOW.minus(Duration.ofHours(12)).plus(Duration.ofMinutes(10));
    Instant sessionEnd = NOW.plus(Duration.ofMinutes(10));
    assertThat(jwt.accessTokenExpiresAt(NOW, sessionStartedAt)).isEqualTo(sessionEnd);
    assertThat(jwt.refreshTokenExpiresAt(NOW, sessionStartedAt)).isEqualTo(sessionEnd);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrupassProperties.class)
  static class PropertiesConfig {}

  @Test
  void 잘못된_값이면_애플리케이션이_뜨지_않는다() {
    ApplicationContextRunner runner =
        new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    runner.run(context -> assertThat(context).hasNotFailed());
    runner
        .withPropertyValues("trupass.auth.jwt.refresh-token-ttl=0")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("trupass.auth.jwt.session-max-age=0")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("trupass.auth.jwt.session-max-age=60s")
        .run(context -> assertThat(context).hasFailed());
  }

  private static void assertBindFails(String key, String value, String message) {
    assertThatThrownBy(() -> jwt(Map.of(key, value)))
        .isInstanceOf(BindException.class)
        .hasRootCauseInstanceOf(IllegalArgumentException.class)
        .rootCause()
        .hasMessageContaining(message);
  }

  private static TrupassProperties.Jwt jwt(Map<String, String> values) {
    return new Binder(new MapConfigurationPropertySource(values))
        .bindOrCreate("trupass", TrupassProperties.class)
        .auth()
        .jwt();
  }
}
