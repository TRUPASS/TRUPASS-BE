package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.trip.dto.TripResDTO.TripDay;
import com.trupass.core.domain.trip.dto.TripResDTO.TripScheduleType;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/** 항공 · 숙소 날짜로 날짜별 일정을 만든다. */
final class TripSchedule {
  private TripSchedule() {}

  /**
   * @param outboundDeparture 가는 편 출발일
   * @param inboundDeparture 오는 편 출발일. 편도면 null
   * @return 날짜 순. 하루 안에서는 가는 편 → 체크인 → 체크아웃 → 오는 편 순. 체크인 다음 날부터 체크아웃 전날까지는 자유 일정 하나로 묶는다(1박이면 없다)
   */
  static List<TripDay> of(
      LocalDate outboundDeparture,
      LocalDate checkIn,
      LocalDate checkOut,
      @Nullable LocalDate inboundDeparture) {
    TreeMap<LocalDate, List<TripScheduleType>> days = new TreeMap<>();
    add(days, outboundDeparture, TripScheduleType.OUTBOUND_FLIGHT);
    add(days, checkIn, TripScheduleType.CHECK_IN);
    LocalDate firstFree = checkIn.plusDays(1);
    boolean free = firstFree.isBefore(checkOut);
    if (free) {
      add(days, firstFree, TripScheduleType.FREE);
    }
    add(days, checkOut, TripScheduleType.CHECK_OUT);
    if (inboundDeparture != null) {
      add(days, inboundDeparture, TripScheduleType.INBOUND_FLIGHT);
    }
    LocalDate lastFree = checkOut.minusDays(1);
    return days.entrySet().stream()
        .map(e ->
            new TripDay(
                e.getKey(),
                free && e.getKey().equals(firstFree) ? lastFree : e.getKey(),
                List.copyOf(e.getValue())))
        .toList();
  }

  private static void add(
      TreeMap<LocalDate, List<TripScheduleType>> days, LocalDate date, TripScheduleType type) {
    days.computeIfAbsent(date, ignored -> new ArrayList<>()).add(type);
  }
}
