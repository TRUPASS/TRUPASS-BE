package com.trupass.core.domain.autopayment.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PriceWatchScheduleTest {

  @ParameterizedTest
  @CsvSource({
    "2026-12-01T09:16:59, 2026-12-01T09:17:00",
    "2026-12-01T09:17:00, 2026-12-01T21:17:00",
    "2026-12-01T21:17:00, 2026-12-02T09:17:00",
    "2026-12-31T23:30:00, 2027-01-01T09:17:00",
  })
  void 간격이_12시간이면_하루_두_번_같은_분에_검색한다(String now, String next) {
    PriceWatchSchedule schedule = new PriceWatchSchedule(12, 9, 17);
    assertThat(schedule.times()).containsExactly(LocalTime.of(9, 17), LocalTime.of(21, 17));
    assertThat(schedule.nextAfter(seoul(now))).isEqualTo(seoul(next));
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-01T09:00:00, 2026-12-01T21:17:00",
    "2026-12-01T21:17:00, 2026-12-02T21:17:00",
    "2026-12-31T21:18:00, 2027-01-01T21:17:00",
  })
  void 간격이_24시간이면_하루_한_번만_검색한다(String now, String next) {
    PriceWatchSchedule schedule = new PriceWatchSchedule(24, 21, 17);
    assertThat(schedule.times()).containsExactly(LocalTime.of(21, 17));
    assertThat(schedule.nextAfter(seoul(now))).isEqualTo(seoul(next));
  }

  @Test
  void 늦게_시작해도_그_회차의_시각을_준다() {
    PriceWatchSchedule schedule = new PriceWatchSchedule(12, 9, 17);
    Instant morning = Instant.parse("2026-12-02T00:17:00Z");
    assertThat(schedule.latestAt(morning)).isEqualTo(morning);
    assertThat(schedule.latestAt(Instant.parse("2026-12-02T02:17:00Z"))).isEqualTo(morning);
    assertThat(schedule.latestAt(Instant.parse("2026-12-01T22:00:00Z")))
        .isEqualTo(Instant.parse("2026-12-01T12:17:00Z"));
  }

  @Test
  void 없는_간격이나_시각은_만들_수_없다() {
    assertThatThrownBy(() -> new PriceWatchSchedule(6, 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PriceWatchSchedule(12, 12, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PriceWatchSchedule(24, 24, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PriceWatchSchedule(24, 9, 60))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Instant seoul(String time) {
    return OffsetDateTime.parse(time + "+09:00").toInstant();
  }
}
