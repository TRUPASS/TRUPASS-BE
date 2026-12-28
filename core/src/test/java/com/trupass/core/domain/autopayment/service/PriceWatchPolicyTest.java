package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PriceWatchPolicyTest {

  @ParameterizedTest
  @CsvSource({
    "2026-12-01T00:00:00, 2026-12-01T09:00:00",
    "2026-12-01T08:59:59, 2026-12-01T09:00:00",
    "2026-12-01T09:00:00, 2026-12-01T21:00:00",
    "2026-12-01T09:07:00, 2026-12-01T21:00:00",
    "2026-12-01T21:00:00, 2026-12-02T09:00:00",
    "2026-12-31T23:30:00, 2027-01-01T09:00:00",
  })
  void 다음_회차는_한국_시간_오전_9시와_오후_9시_중_가까운_때다(String now, String next) {
    PriceWatchPolicy policy = new PriceWatchPolicy(List.of("21:00", "09:00"));
    assertThat(policy.nextRound(seoul(now))).isEqualTo(seoul(next));
  }

  @Test
  void 시각이_없거나_잘못되면_서버가_뜨지_않는다() {
    assertThatThrownBy(() -> new PriceWatchPolicy(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PriceWatchPolicy(List.of("9시")))
        .isInstanceOf(DateTimeParseException.class);
  }

  private static Instant seoul(String time) {
    return OffsetDateTime.parse(time + "+09:00").toInstant();
  }
}
