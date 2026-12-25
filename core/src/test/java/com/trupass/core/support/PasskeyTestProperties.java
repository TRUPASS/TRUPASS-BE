package com.trupass.core.support;

import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.List;

/** 단위 테스트용 설정. 패스키와 JWT 수명만 채우고 나머지는 비운다. 값은 {@code application.yml}의 기본값과 같다. */
public final class PasskeyTestProperties {
  private PasskeyTestProperties() {}

  /** 기본값: challenge · 재확인 토큰 5분, 최근 로그인 10분, ID 토큰 5분, 삭제 승인 72시간, 최대 10개. */
  public static TrupassProperties.Passkey passkey() {
    return new TrupassProperties.Passkey(
        PasskeyTestAuthenticator.RP_ID,
        "Trupass",
        List.of(PasskeyTestAuthenticator.ORIGIN),
        Duration.ofMinutes(5),
        Duration.ofMinutes(5),
        Duration.ofMinutes(10),
        Duration.ofMinutes(5),
        Duration.ofHours(72),
        10,
        new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true));
  }

  public static TrupassProperties properties() {
    return properties(passkey());
  }

  public static TrupassProperties properties(TrupassProperties.Passkey passkey) {
    return new TrupassProperties(
        null,
        null,
        null,
        null,
        null,
        new TrupassProperties.Auth(
            null,
            new TrupassProperties.Jwt(
                null,
                null,
                "trupass",
                Duration.ofMinutes(30),
                Duration.ofHours(3),
                Duration.ofHours(12))),
        null,
        null,
        null,
        null,
        passkey,
        null,
        null,
        null,
        null);
  }
}
