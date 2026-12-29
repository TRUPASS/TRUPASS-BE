package com.trupass.core.domain.search.service;

import static com.trupass.core.domain.search.service.SearchFixtures.DEPARTURE;
import static com.trupass.core.domain.search.service.SearchFixtures.RETURN;
import static com.trupass.core.domain.search.service.SearchFixtures.criteria;
import static com.trupass.core.domain.search.service.SearchFixtures.flight;
import static com.trupass.core.domain.search.service.SearchFixtures.slice;
import static com.trupass.core.domain.search.service.SearchFixtures.stay;
import static com.trupass.core.domain.search.service.SearchFixtures.usd1400;
import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** 넓힌 날짜 항공은 합성 데이터({@link #flightOn})다. */
class ResultSearcherTest {

  private final Clock clock = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), ZoneOffset.UTC);

  @Test
  void 요청한_날짜만_requestedDates가_true이고_넓힌_날짜와_추가_숙소는_false다() {
    List<SearchClientReqDTO.Flight> flightRequests = new CopyOnWriteArrayList<>();
    List<SearchClientReqDTO.Stay> stayRequests = new CopyOnWriteArrayList<>();
    FlightSearchClient flights =
        request -> {
          flightRequests.add(request);
          return request.departureDate().equals(DEPARTURE)
              ? List.of(flight("KE", "300", "KE703", LocalTime.of(9, 0)))
              : List.of(flightOn(request.departureDate(), request.returnDate()));
        };
    StaySearchClient stays =
        request -> {
          stayRequests.add(request);
          return List.of(stay("h1", 300_000L, 8.5, 100));
        };

    new ResultSearcher(flights, stays, new ResultRanker(usd1400()), clock)
        .search(criteria(), StayTaste.NONE, null, new HashMap<>(), n -> {});

    SearchClientReqDTO.Flight baseFlight =
        new SearchClientReqDTO.Flight(
            "SEL",
            "OSA",
            DEPARTURE,
            RETURN,
            2,
            null,
            null,
            TripRecommendationService.MAX_CONNECTIONS,
            true);
    assertThat(flightRequests.stream().filter(SearchClientReqDTO.Flight::requestedDates))
        .containsExactly(baseFlight);
    List<SearchClientReqDTO.Flight> widened =
        flightRequests.stream().filter(r -> !r.requestedDates()).toList();
    assertThat(widened).isNotEmpty().noneMatch(r -> r.departureDate().equals(DEPARTURE));

    List<SearchClientReqDTO.Stay> requestedStays =
        stayRequests.stream().filter(SearchClientReqDTO.Stay::requestedDates).toList();
    assertThat(requestedStays).hasSize(1);
    assertThat(requestedStays.getFirst().checkin()).isEqualTo(DEPARTURE);
    assertThat(requestedStays.getFirst().checkout()).isEqualTo(RETURN);
    List<SearchClientReqDTO.Stay> extraStays =
        stayRequests.stream().filter(r -> !r.requestedDates()).toList();
    assertThat(extraStays).isNotEmpty().noneMatch(r -> r.checkin().equals(DEPARTURE));
  }

  /** 합성 데이터: 그 날짜의 LJ 직항 왕복(USD 150.00, GMP ↔ KIX). */
  private static FlightOffer flightOn(LocalDate departure, LocalDate returning) {
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_LJ_" + departure,
        "LJ",
        "LJ Airways",
        Money.fromDecimal(new BigDecimal("150.00"), "USD"),
        null,
        List.of(
            slice("GMP", "KIX", "LJ201", departure.atTime(9, 0), Duration.ofMinutes(110)),
            slice("KIX", "GMP", "LJ202", returning.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }
}
