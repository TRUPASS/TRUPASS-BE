package com.trupass.core.domain.autopayment.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 사용자가 패스키로 서명하는 조건부 자동 결제의 조건 전부.
 *
 * @param searchId 조건을 가져온 검색
 * @param targetAmount 항공 + 숙소 합계가 이 금액 이하일 때 결제한다
 * @param deadline 이날(한국 시간)까지 찾는다
 * @param waitMinutes 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간
 * @param nightPaymentAgreed 밤(23시~8시)에도 결제하는 데 동의했는가
 */
public record PriceWatchTerms(
    Long searchId,
    int versionNo,
    String destination,
    LocalDate departureDate,
    LocalDate returnDate,
    long targetAmount,
    String currency,
    LocalDate deadline,
    List<Long> travelerIds,
    PriceWatchSchedule schedule,
    int waitMinutes,
    boolean nightPaymentAgreed) {

  public PriceWatchTerms {
    travelerIds = List.copyOf(travelerIds);
  }

  /** 기한으로 고른 날이 끝나는 시각. 이때부터는 결제를 시작하지 않는다. */
  public Instant deadlineAt() {
    return deadline.plusDays(1).atStartOfDay(PriceWatchSchedule.SEOUL).toInstant();
  }
}
