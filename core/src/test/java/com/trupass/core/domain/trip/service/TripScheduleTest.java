package com.trupass.core.domain.trip.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.trip.dto.TripResDTO.TripDay;
import com.trupass.core.domain.trip.dto.TripResDTO.TripScheduleType;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 날짜별 일정: 순서, 자유 일정 묶기, 1박 · 편도 · 밤 비행. */
class TripScheduleTest {
  @Test
  void 가는_날_자유_일정_오는_날로_나누고_자유_일정은_하나로_묶는다() {
    assertThat(TripSchedule.of(day(18), day(18), day(21), day(21)))
        .containsExactly(
            one(18, TripScheduleType.OUTBOUND_FLIGHT, TripScheduleType.CHECK_IN),
            new TripDay(day(19), day(20), List.of(TripScheduleType.FREE)),
            one(21, TripScheduleType.CHECK_OUT, TripScheduleType.INBOUND_FLIGHT));
  }

  @Test
  void 일박이면_자유_일정이_없고_이박이면_하루다() {
    assertThat(TripSchedule.of(day(18), day(18), day(19), day(19)))
        .extracting(TripDay::date)
        .containsExactly(day(18), day(19));
    assertThat(TripSchedule.of(day(18), day(18), day(20), day(20)).get(1))
        .isEqualTo(one(19, TripScheduleType.FREE));
  }

  @Test
  void 밤_비행이면_도착한_날_체크인하고_새벽_편이면_체크아웃_다음_날_돌아온다() {
    assertThat(TripSchedule.of(day(18), day(19), day(21), day(22)))
        .containsExactly(
            one(18, TripScheduleType.OUTBOUND_FLIGHT),
            one(19, TripScheduleType.CHECK_IN),
            one(20, TripScheduleType.FREE),
            one(21, TripScheduleType.CHECK_OUT),
            one(22, TripScheduleType.INBOUND_FLIGHT));
  }

  @Test
  void 편도면_체크아웃으로_끝난다() {
    assertThat(TripSchedule.of(day(18), day(18), day(19), null))
        .last()
        .isEqualTo(one(19, TripScheduleType.CHECK_OUT));
  }

  private static LocalDate day(int day) {
    return LocalDate.of(2026, 12, day);
  }

  private static TripDay one(int day, TripScheduleType... items) {
    return new TripDay(day(day), day(day), List.of(items));
  }
}
