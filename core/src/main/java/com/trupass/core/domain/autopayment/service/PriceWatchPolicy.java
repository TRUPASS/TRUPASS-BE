package com.trupass.core.domain.autopayment.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 조건부 자동 결제의 시간 규칙. */
@Component
class PriceWatchPolicy {
  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /** 오늘부터 이만큼 뒤까지 기한으로 정할 수 있다. */
  static final int MAX_DAYS = 30;

  /** 회차 하나가 이 시간 안에 끝나지 않으면 포기하고 다음 회차로 넘어간다. 검색은 보통 1분 안에 끝난다. */
  static final Duration ROUND_LIMIT = Duration.ofMinutes(30);

  private final Duration interval;

  PriceWatchPolicy(@Value("${trupass.auto-payment.price-watch.interval:12h}") Duration interval) {
    if (!interval.isPositive()) {
      throw new IllegalArgumentException("price watch interval must be positive: " + interval);
    }
    this.interval = interval;
  }

  /** 다음 회차. 검색에 실패했어도 앞당기지 않는다. 검색마다 유료 API를 쓴다. */
  Instant nextRound(Instant now) {
    return now.plus(interval);
  }

  /** 고른 날이 끝나는 시각. 이때부터는 결제를 시작하지 않는다. */
  static Instant endOf(LocalDate deadline) {
    return deadline.plusDays(1).atStartOfDay(SEOUL).toInstant();
  }

  static boolean deadlineAllowed(LocalDate deadline, LocalDate departure, Instant now) {
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return deadline.isAfter(today)
        && !deadline.isAfter(today.plusDays(MAX_DAYS))
        && deadline.isBefore(departure);
  }
}
