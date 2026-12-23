package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code trupass.passkey} 값 검사. 기간 · 개수가 틀리면 기동을 막고, RP ID · origin이 비어도 기동은 한다. */
class PasskeyPropertiesTest {
  private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);

  @Test
  void 기간이_0_이하이면_예외다() {
    for (Duration invalid : new Duration[] {Duration.ZERO, Duration.ofSeconds(-1), null}) {
      assertRejected(
          () ->
              passkey(invalid, FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, Duration.ofHours(72), 10),
          "trupass.passkey.challenge-ttl must be positive");
      assertRejected(
          () ->
              passkey(FIVE_MINUTES, invalid, FIVE_MINUTES, FIVE_MINUTES, Duration.ofHours(72), 10),
          "trupass.passkey.step-up-token-ttl must be positive");
      assertRejected(
          () ->
              passkey(FIVE_MINUTES, FIVE_MINUTES, invalid, FIVE_MINUTES, Duration.ofHours(72), 10),
          "trupass.passkey.recent-login-window must be positive");
      assertRejected(
          () ->
              passkey(FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, invalid, Duration.ofHours(72), 10),
          "trupass.passkey.login-token-max-age must be positive");
    }
  }

  @Test
  void 삭제_승인_최소_나이는_0은_되고_음수는_예외다() {
    assertThatCode(() ->
            passkey(FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, Duration.ZERO, 10))
        .doesNotThrowAnyException();
    for (Duration invalid : new Duration[] {Duration.ofSeconds(-1), null}) {
      assertRejected(
          () -> passkey(FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, invalid, 10),
          "trupass.passkey.delete-approval-min-age must not be negative");
    }
  }

  @Test
  void 최대_개수가_1보다_작으면_예외다() {
    for (int invalid : new int[] {0, -1}) {
      assertRejected(
          () ->
              passkey(
                  FIVE_MINUTES,
                  FIVE_MINUTES,
                  FIVE_MINUTES,
                  FIVE_MINUTES,
                  Duration.ofHours(72),
                  invalid),
          "trupass.passkey.max-per-user must be at least 1");
    }
    assertThat(
            passkey(FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, FIVE_MINUTES, Duration.ofHours(72), 1)
                .maxPerUser())
        .isEqualTo(1);
  }

  @Test
  void RP_ID와_origin이_비어도_예외를_던지지_않는다() {
    // 값이 틀려도 기동은 하고, 패스키 기능과 민감 동작만 닫는다(PasskeyRelyingParty).
    assertThatCode(() ->
            new TrupassProperties.Passkey(
                "",
                "",
                List.of(),
                FIVE_MINUTES,
                FIVE_MINUTES,
                FIVE_MINUTES,
                FIVE_MINUTES,
                Duration.ofHours(72),
                10,
                new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true)))
        .doesNotThrowAnyException();
    assertThatCode(() ->
            new TrupassProperties.Passkey(
                null,
                null,
                null,
                FIVE_MINUTES,
                FIVE_MINUTES,
                FIVE_MINUTES,
                FIVE_MINUTES,
                Duration.ofHours(72),
                10,
                new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true)))
        .doesNotThrowAnyException();
  }

  private static TrupassProperties.Passkey passkey(
      Duration challengeTtl,
      Duration stepUpTokenTtl,
      Duration recentLoginWindow,
      Duration loginTokenMaxAge,
      Duration deleteApprovalMinAge,
      int maxPerUser) {
    return new TrupassProperties.Passkey(
        "localhost",
        "Trupass",
        List.of("http://localhost:5173"),
        challengeTtl,
        stepUpTokenTtl,
        recentLoginWindow,
        loginTokenMaxAge,
        deleteApprovalMinAge,
        maxPerUser,
        new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true));
  }

  private static void assertRejected(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String message) {
    assertThatThrownBy(call).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
  }
}
