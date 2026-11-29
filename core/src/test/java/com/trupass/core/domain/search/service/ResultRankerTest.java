package com.trupass.core.domain.search.service;

import static com.trupass.core.domain.search.service.SearchFixtures.DEPARTURE;
import static com.trupass.core.domain.search.service.SearchFixtures.RETURN;
import static com.trupass.core.domain.search.service.SearchFixtures.criteria;
import static com.trupass.core.domain.search.service.SearchFixtures.flight;
import static com.trupass.core.domain.search.service.SearchFixtures.slice;
import static com.trupass.core.domain.search.service.SearchFixtures.stay;
import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSegment;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSlice;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.service.ResultRanker.FlightPick;
import com.trupass.core.domain.search.service.ResultRanker.RankedFlight;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultRanker.RankedStay;
import com.trupass.core.domain.search.service.ResultRanker.StayChoice;
import com.trupass.core.domain.search.service.ResultRanker.StayDates;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResultRankerTest {
  private static final StayDates REQUESTED = new StayDates(DEPARTURE, RETURN);
  private static final StayDates NEXT_DAY =
      new StayDates(DEPARTURE.plusDays(1), RETURN.plusDays(1));

  private final ResultRanker ranker = new ResultRanker(SearchFixtures.usd1400());
  private final Set<String> notes = new LinkedHashSet<>();

  // ---- 항공 순위 ----

  @Test
  void 요청한_날짜와_시간대가_먼저고_가까운_날짜_다음_시간대_밖은_마지막이다() {
    SearchCriteria morning = criteria(null, null, LocalTime.of(6, 0), LocalTime.of(12, 0));
    List<FlightOffer> offers =
        List.of(
            roundTrip("A1", "300", DEPARTURE.atTime(9, 0), RETURN),
            roundTrip("B1", "100", DEPARTURE.atTime(15, 0), RETURN),
            roundTrip("C1", "150", DEPARTURE.plusDays(1).atTime(8, 0), RETURN.plusDays(1)),
            roundTrip("D1", "120", DEPARTURE.minusDays(2).atTime(10, 0), RETURN.minusDays(2)),
            roundTrip("E1", "50", DEPARTURE.plusDays(4).atTime(9, 0), RETURN.plusDays(4)));

    List<FlightPick> picks = ranker.rankFlights(offers, morning);

    assertThat(picks).extracting(ResultRankerTest::number).containsExactly("A1", "C1", "D1");
    assertThat(picks).extracting(FlightPick::dayShift).containsExactly(0, 1, -2);
    assertThat(picks).allMatch(FlightPick::inWindow);
    assertThat(picks.get(1).dates()).isEqualTo(NEXT_DAY);
    assertThat(picks.get(1).fitText()).isEqualTo("요청일보다 하루 늦은 12월 21일 오전 8:00 출발");
    assertThat(ranker.matchingFlightCount(offers.subList(0, 2), morning)).isEqualTo(1);
  }

  @Test
  void 같은_단계에서는_예산_안_경유_적은_순_싼_순이다() {
    SearchCriteria budget = criteria(1_000_000L, null, null, null);
    List<FlightOffer> offers =
        List.of(
            roundTrip("O1", "800", DEPARTURE.atTime(9, 0), RETURN), // 1,120,000원: 예산 넘음
            oneStop("S1", "200", DEPARTURE.atTime(8, 0)), // 280,000원: 경유 1회
            roundTrip("P1", "300", DEPARTURE.atTime(11, 0), RETURN), // 420,000원
            roundTrip("Q1", "400", DEPARTURE.atTime(7, 0), RETURN)); // 560,000원

    assertThat(ranker.rankFlights(offers, budget))
        .extracting(ResultRankerTest::number)
        .containsExactly("P1", "Q1", "S1");
  }

  @Test
  void 가짜_항공사는_빼고_같은_비행기는_가장_싼_운임만_남긴다() {
    List<FlightPick> picks =
        ranker.rankFlights(
            List.of(
                flight("ZZ", "10", "ZZ1", LocalTime.of(9, 0)),
                flight("KE", "300", "KE703", LocalTime.of(9, 0)),
                flight("KE", "250", "KE703", LocalTime.of(9, 0))),
            criteria());

    assertThat(picks).hasSize(1);
    assertThat(picks.getFirst().offer().offerId()).isEqualTo("off_KE703_250");
    assertThat(picks.getFirst().priceKrw()).isEqualTo(Money.krw(350_000));
    assertThat(picks.getFirst().dates()).isEqualTo(REQUESTED);
  }

  @Test
  void 맞춤_문구는_날짜_차이와_시간대를_말한다() {
    assertThat(ResultRanker.fitText(LocalDateTime.of(2026, 12, 20, 9, 10), 0, true, false))
        .isEqualTo("요청한 12월 20일 오전 9:10 출발");
    assertThat(ResultRanker.fitText(LocalDateTime.of(2026, 12, 21, 14, 30), 1, false, true))
        .isEqualTo("요청일보다 하루 늦은 12월 21일 오후 2:30 출발 (원하는 시간대 밖)");
    assertThat(ResultRanker.fitText(LocalDateTime.of(2026, 12, 18, 9, 0), -2, true, true))
        .isEqualTo("요청일보다 이틀 이른 12월 18일 오전 9:00 출발");
  }

  // ---- 숙소 순위 ----

  @Test
  void 숙소는_평점_1_2위와_남은_곳_중_가장_싼_곳이다() {
    List<StayChoice> picked =
        ranker.rankStays(
            List.of(
                stay("H1", 300_000, 9.0, 100),
                stay("H2", 250_000, 8.5, 50),
                stay("H3", 100_000, 7.0, 30),
                stay("H4", 120_000, 6.0, 40),
                stay("H5", 90_000, 9.8, 5), // 리뷰가 적다
                stay("H6", 80_000, 9.5, 100, false)), // 세금 별도
            Money.krw(140_000),
            null,
            null,
            notes);

    assertThat(picked).extracting(c -> c.offer().hotelId()).containsExactly("H1", "H2", "H3");
    assertThat(notes).isEmpty();
  }

  @Test
  void 항공과_합쳐_예산_안인_숙소를_먼저_고르고_모자라면_넘는_숙소를_싼_순으로_채운다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 500_000, 9.5, 100),
            stay("H2", 300_000, 8.0, 100),
            stay("H3", 200_000, 7.5, 100),
            stay("H4", 150_000, 7.0, 100));
    Money flight = Money.krw(140_000);

    assertThat(ranker.rankStays(offers, flight, 600_000L, null, notes))
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H2", "H3", "H4");
    assertThat(ranker.rankStays(offers, flight, 300_000L, null, notes))
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H4", "H3", "H2");
    assertThat(notes).isEmpty();

    assertThat(ranker.rankStays(offers, flight, 100_000L, null, notes))
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H1", "H2", "H4");
    assertThat(notes).containsExactly("항공과 합쳐 예산 안에 드는 숙소가 없어 예산을 넘는 숙소도 골랐습니다.");
  }

  @Test
  void 리뷰_점수를_넘는_숙소가_없으면_점수_조건_없이_고르고_안내한다() {
    List<StayChoice> picked =
        ranker.rankStays(
            List.of(stay("H1", 300_000, 8.0, 100), stay("H2", 200_000, 7.0, 100)),
            Money.krw(140_000),
            null,
            9.0,
            notes);

    assertThat(picked).hasSize(2);
    assertThat(notes).containsExactly("리뷰 점수 9.0점 이상인 숙소가 없어 점수 조건 없이 골랐습니다.");
  }

  // ---- 합치기 ----

  @Test
  void 항공마다_그_일정의_숙소를_붙이고_일정이_같으면_같은_숙소_후보를_쓴다() {
    List<FlightPick> picks =
        ranker.rankFlights(
            List.of(
                roundTrip("KE1", "300", DEPARTURE.atTime(9, 0), RETURN),
                roundTrip("NH1", "200", DEPARTURE.atTime(13, 0), RETURN),
                roundTrip("JL1", "150", DEPARTURE.plusDays(1).atTime(8, 0), RETURN.plusDays(1))),
            criteria());
    Map<StayDates, List<StayOffer>> staysByDates =
        Map.of(
            REQUESTED,
            List.of(
                stay("H1", 300_000, 9.0, 100),
                stay("H2", 250_000, 8.5, 50),
                stay("H3", 100_000, 7.0, 30)),
            NEXT_DAY,
            List.of(stay("H1", 320_000, 9.0, 100), stay("H7", 90_000, 8.0, 40)));

    RankedResults results = ranker.assemble(picks, staysByDates, criteria());

    List<RankedFlight> flights = results.flights();
    assertThat(flights)
        .extracting(f -> number(f.candidate().offer()))
        .containsExactly("NH1", "KE1", "JL1");
    assertThat(flights).extracting(RankedFlight::key).containsExactly("F1", "F2", "F3");
    assertThat(flights).extracting(RankedFlight::rank).containsExactly(1, 2, 3);
    assertThat(flights)
        .extracting(RankedFlight::tag)
        .containsExactly(ResultRanker.TAG_RECOMMENDED, null, ResultRanker.TAG_CHEAPEST);

    assertThat(flights.get(0).stays())
        .extracting(RankedStay::key)
        .containsExactly("S1", "S2", "S3");
    assertThat(flights.get(1).stays())
        .extracting(RankedStay::key)
        .containsExactly("S1", "S2", "S3");
    assertThat(flights.get(0).stays())
        .extracting(RankedStay::tag)
        .containsExactly(ResultRanker.TAG_RECOMMENDED, null, ResultRanker.TAG_CHEAPEST);
    // 다음 날 일정은 같은 호텔(H1)이라도 날짜가 달라 다른 후보다.
    assertThat(flights.get(2).stays()).extracting(RankedStay::key).containsExactly("S4", "S5");
    assertThat(flights.get(2).stays())
        .extracting(s -> s.candidate().offer().hotelId())
        .containsExactly("H1", "H7");
    assertThat(flights.get(2).stays()).allMatch(s -> s.dates().equals(NEXT_DAY));
    assertThat(results.distinctStays()).hasSize(5);

    assertThat(results.widenedDays()).isEqualTo(1);
    assertThat(results.notes()).containsExactly("요청한 날짜·시간대에 맞는 항공편이 적어 앞뒤 1일 항공편도 함께 골랐습니다.");

    CandidateSelector.Candidates forAgent = results.forAgent();
    assertThat(forAgent.flights()).extracting(f -> f.key()).containsExactly("F1", "F2");
    assertThat(forAgent.stays()).extracting(s -> s.key()).containsExactly("S1", "S2", "S3");
  }

  @Test
  void 일정에_맞는_숙소가_없는_항공은_빼고_순위를_다시_매긴다() {
    List<FlightPick> picks =
        ranker.rankFlights(
            List.of(
                roundTrip("KE1", "300", DEPARTURE.atTime(9, 0), RETURN),
                roundTrip("NH1", "200", DEPARTURE.atTime(13, 0), RETURN),
                roundTrip("JL1", "150", DEPARTURE.plusDays(1).atTime(8, 0), RETURN.plusDays(1))),
            criteria());

    RankedResults results =
        ranker.assemble(
            picks, Map.of(REQUESTED, List.of(stay("H1", 300_000, 9.0, 100))), criteria());

    assertThat(results.flights()).extracting(RankedFlight::key).containsExactly("F1", "F2");
    assertThat(results.flights()).extracting(RankedFlight::rank).containsExactly(1, 2);
    assertThat(results.widenedDays()).isZero();
    assertThat(results.notes()).containsExactly("일정에 맞는 숙소가 없는 항공편은 뺐습니다.");

    assertThat(ranker.assemble(picks, Map.of(), criteria()).flights()).isEmpty();
  }

  @Test
  void 가장_싼_태그는_1순위가_가장_싸면_붙이지_않는다() {
    assertThat(ResultRanker.cheapestIndex(List.of(Money.krw(100), Money.krw(50), Money.krw(50))))
        .isEqualTo(1);
    assertThat(ResultRanker.cheapestIndex(List.of(Money.krw(50), Money.krw(100)))).isEqualTo(-1);
    assertThat(ResultRanker.cheapestIndex(List.of(Money.krw(50), Money.krw(50)))).isEqualTo(-1);
    assertThat(ResultRanker.cheapestIndex(List.of())).isEqualTo(-1);
  }

  // ---- 데이터 ----

  /** 직항 왕복. 오는 편은 {@code returns} 10:00 출발. */
  private static FlightOffer roundTrip(
      String number, String usd, LocalDateTime departs, LocalDate returns) {
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        "KE",
        "Korean Air",
        Money.fromDecimal(new BigDecimal(usd), "USD"),
        null,
        List.of(
            slice("GMP", "KIX", number, departs, Duration.ofMinutes(110)),
            slice("KIX", "GMP", number + "R", returns.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }

  /** 가는 편이 나리타를 거치는(경유 1회) 왕복. */
  private static FlightOffer oneStop(String number, String usd, LocalDateTime departs) {
    LocalDateTime transfer = departs.plusHours(2);
    LocalDateTime arrives = departs.plusHours(6);
    FlightSlice outbound =
        new FlightSlice(
            "GMP",
            "KIX",
            departs,
            arrives,
            Duration.ofHours(6),
            List.of(
                new FlightSegment(number, "Carrier", "GMP", "NRT", departs, transfer),
                new FlightSegment(
                    number + "B", "Carrier", "NRT", "KIX", transfer.plusHours(2), arrives)));
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        "KE",
        "Korean Air",
        Money.fromDecimal(new BigDecimal(usd), "USD"),
        null,
        List.of(
            outbound,
            slice("KIX", "GMP", number + "R", RETURN.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }

  private static String number(FlightPick pick) {
    return number(pick.offer());
  }

  private static String number(FlightOffer offer) {
    return offer.slices().getFirst().segments().getFirst().flightNumber();
  }
}
