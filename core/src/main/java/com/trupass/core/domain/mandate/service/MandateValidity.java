package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;

/**
 * 결제 권한 유효기간. 날짜는 한국 시간이고 시작 · 끝 모두 그날 하루를 포함한다.
 *
 * <p>시작은 서명한 날이다. 끝은 {@code ONE_YEAR}면 1년 뒤 하루 전, {@code SIX_MONTHS}면 6개월 뒤 하루 전이다(예: 2026-11-10 시작
 * → 2027-11-09 끝). {@code CUSTOM}은 오늘부터 {@code ONE_YEAR}의 끝까지만 받는다. 권한이 오래 살아 있을수록 유출됐을 때 위험이 커서
 * 1년을 넘기려면 다시 서명하게 한다.
 */
record MandateValidity(LocalDate validFrom, LocalDate validUntil) {
  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /**
   * @param customValidUntil {@code CUSTOM}일 때 사용자가 고른 끝 날짜. 그 밖에는 null
   * @throws GeneralException {@code CUSTOM}의 끝이 과거이거나 1년을 넘으면 {@code MANDATE400_1}
   */
  static MandateValidity of(TermType termType, @Nullable LocalDate customValidUntil, Instant now) {
    LocalDate today = now.atZone(SEOUL).toLocalDate();
    LocalDate oneYearEnd = today.plusYears(1).minusDays(1);
    LocalDate until =
        switch (termType) {
          case SIX_MONTHS -> today.plusMonths(6).minusDays(1);
          case ONE_YEAR -> oneYearEnd;
          case CUSTOM -> {
            if (customValidUntil == null
                || customValidUntil.isBefore(today)
                || customValidUntil.isAfter(oneYearEnd)) {
              throw new GeneralException(MandateErrorCode.INVALID_VALIDITY);
            }
            yield customValidUntil;
          }
        };
    return new MandateValidity(today, until);
  }
}
