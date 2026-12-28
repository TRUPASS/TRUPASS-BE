package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatchSchedule;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Component;

/** 조건부 자동 결제의 시간 규칙. */
@Component
class PriceWatchPolicy {
  /** 오늘부터 이만큼 뒤까지 기한으로 정할 수 있다. */
  static final int MAX_DAYS = 30;

  /** 회차 하나가 이 시간 안에 끝나지 않으면 포기하고 다음 회차로 넘어간다. 검색은 보통 1분 안에 끝난다. */
  static final Duration ROUND_LIMIT = Duration.ofMinutes(30);

  /** 직접 켠 자동 결제가 끝나기를 기다리거나 검색을 하지 못했을 때 다시 보는 간격. */
  static final Duration POSTPONE = Duration.ofMinutes(5);

  /** 이번 회차에만 맞지 않은 까닭. 돈이 움직이기 전이고 다음 회차에는 될 수 있어 계속 기다린다. 여기에 없으면 끝낸다. */
  private static final Set<AutoPaymentReason> NEXT_ROUND =
      EnumSet.of(
          AutoPaymentReason.OVER_TARGET,
          AutoPaymentReason.OVER_BUDGET,
          AutoPaymentReason.OVER_MONTHLY_LIMIT,
          AutoPaymentReason.QUOTE_FAILED,
          AutoPaymentReason.QUOTE_TOO_SHORT,
          AutoPaymentReason.NOTICE_NOT_SENT);

  /** 고른 시간대 안에서 검색할 분. 같은 시간대를 고른 예약이 한꺼번에 검색하지 않게 예약마다 다르다. */
  int pickMinute() {
    return ThreadLocalRandom.current().nextInt(60);
  }

  static boolean waitsForNextRound(AutoPaymentReason reason) {
    return NEXT_ROUND.contains(reason);
  }

  /** 고른 날이 끝나는 시각. 이때부터는 결제를 시작하지 않는다. */
  static Instant endOf(LocalDate deadline) {
    return deadline.plusDays(1).atStartOfDay(PriceWatchSchedule.SEOUL).toInstant();
  }

  static boolean deadlineAllowed(LocalDate deadline, LocalDate departure, Instant now) {
    LocalDate today = LocalDate.ofInstant(now, PriceWatchSchedule.SEOUL);
    return deadline.isAfter(today)
        && !deadline.isAfter(today.plusDays(MAX_DAYS))
        && deadline.isBefore(departure);
  }
}
