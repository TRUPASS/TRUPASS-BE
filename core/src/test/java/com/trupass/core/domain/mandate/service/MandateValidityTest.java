package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class MandateValidityTest {
  /** 한국 시간 2026-11-10 09:00 */
  private static final Instant NOW = Instant.parse("2026-11-10T00:00:00Z");

  @Test
  void 일년은_1년_뒤_하루_전까지다() {
    assertThat(MandateValidity.of(TermType.ONE_YEAR, null, NOW))
        .isEqualTo(new MandateValidity(date("2026-11-10"), date("2027-11-09")));
  }

  @Test
  void 육개월은_6개월_뒤_하루_전까지다() {
    assertThat(MandateValidity.of(TermType.SIX_MONTHS, null, NOW))
        .isEqualTo(new MandateValidity(date("2026-11-10"), date("2027-05-09")));
  }

  @Test
  void 날짜는_한국_시간으로_센다() {
    // UTC로는 11-10 15:30, 한국 시간으로는 11-11 00:30
    Instant afterMidnightInSeoul = Instant.parse("2026-11-10T15:30:00Z");

    assertThat(MandateValidity.of(TermType.ONE_YEAR, null, afterMidnightInSeoul))
        .isEqualTo(new MandateValidity(date("2026-11-11"), date("2027-11-10")));
  }

  @Test
  void 윤일에_시작해도_끝_날짜가_정해진다() {
    assertThat(MandateValidity.of(TermType.ONE_YEAR, null, Instant.parse("2028-02-29T00:00:00Z")))
        .isEqualTo(new MandateValidity(date("2028-02-29"), date("2029-02-27")));
  }

  @Test
  void 직접_입력은_오늘부터_1년_끝까지만_받는다() {
    assertThat(MandateValidity.of(TermType.CUSTOM, date("2026-11-10"), NOW).validUntil())
        .isEqualTo(date("2026-11-10"));
    assertThat(MandateValidity.of(TermType.CUSTOM, date("2027-11-09"), NOW).validUntil())
        .isEqualTo(date("2027-11-09"));

    assertInvalid(date("2026-11-09"));
    assertInvalid(date("2027-11-10"));
    assertInvalid(null);
  }

  private static void assertInvalid(LocalDate validUntil) {
    assertThatThrownBy(() -> MandateValidity.of(TermType.CUSTOM, validUntil, NOW))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(MandateErrorCode.INVALID_VALIDITY);
  }

  private static LocalDate date(String value) {
    return LocalDate.parse(value);
  }
}
