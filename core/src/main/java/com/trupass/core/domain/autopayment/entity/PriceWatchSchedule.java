package com.trupass.core.domain.autopayment.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 다시 검색하는 시각(한국 시간). 회차마다 같다.
 *
 * @param intervalHours 24면 하루 한 번, 12면 하루 두 번({@code hour}시와 {@code hour + 12}시)
 * @param hour 24면 0~23, 12면 0~11
 */
public record PriceWatchSchedule(int intervalHours, int hour, int minute) {
  public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  public static final int HALF_DAY = 12;
  public static final int DAY = 24;
  private static final LocalTime NIGHT_START = LocalTime.of(23, 0);
  private static final LocalTime NIGHT_END = LocalTime.of(8, 0);

  public PriceWatchSchedule {
    if (intervalHours != HALF_DAY && intervalHours != DAY) {
      throw new IllegalArgumentException("interval must be 12 or 24 hours: " + intervalHours);
    }
    if (hour < 0 || hour >= intervalHours || minute < 0 || minute > 59) {
      throw new IllegalArgumentException("invalid check time: " + hour + ":" + minute);
    }
  }

  /** 하루 중 다시 검색하는 시각. 이른 것부터. */
  public List<LocalTime> times() {
    LocalTime first = LocalTime.of(hour, minute);
    return intervalHours == DAY ? List.of(first) : List.of(first, first.plusHours(HALF_DAY));
  }

  /** 밤(23시~8시)에 검색하는 때가 있는가. */
  public boolean atNight() {
    return times().stream().anyMatch(PriceWatchSchedule::isNight);
  }

  /** 이 시각이 밤(23시~8시, 한국 시간)인가. 잠든 사이라 멈출 기회를 놓치기 쉽다. */
  public static boolean isNight(Instant at) {
    return isNight(LocalTime.ofInstant(at, SEOUL));
  }

  private static boolean isNight(LocalTime time) {
    return !time.isBefore(NIGHT_START) || time.isBefore(NIGHT_END);
  }

  /** 지금까지 온 회차 중 마지막. 늦게 시작하거나 다시 해도 같은 회차면 같은 시각이다. */
  public Instant latestAt(Instant now) {
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return Stream.of(today.minusDays(1), today)
        .flatMap(day -> times().stream().map(time -> day.atTime(time).atZone(SEOUL).toInstant()))
        .filter(round -> !round.isAfter(now))
        .max(Comparator.naturalOrder())
        .orElseThrow();
  }

  /** 지금보다 뒤인 가장 가까운 회차. 검색에 실패했어도 앞당기지 않는다. 검색마다 유료 API를 쓴다. */
  public Instant nextAfter(Instant now) {
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return Stream.of(today, today.plusDays(1))
        .flatMap(day -> times().stream().map(time -> day.atTime(time).atZone(SEOUL).toInstant()))
        .filter(round -> round.isAfter(now))
        .findFirst()
        .orElseThrow();
  }
}
