package com.trupass.core.domain.search.service;

import static com.trupass.core.domain.search.service.SearchFixtures.DEPARTURE;
import static com.trupass.core.domain.search.service.SearchFixtures.RETURN;
import static com.trupass.core.domain.search.service.SearchFixtures.criteria;
import static com.trupass.core.domain.search.service.SearchFixtures.flight;
import static com.trupass.core.domain.search.service.SearchFixtures.slice;
import static com.trupass.core.domain.search.service.SearchFixtures.stay;
import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.Carrier;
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
import com.trupass.core.domain.search.service.ResultRanker.StayRanking;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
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

    assertThat(picks).extracting(ResultRankerTest::number).containsExactly("A1", "C1", "D1", "B1");
    assertThat(picks).extracting(FlightPick::dayShift).containsExactly(0, 1, -2, 0);
    assertThat(picks).extracting(FlightPick::inWindow).containsExactly(true, true, true, false);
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
        .containsExactly("P1", "Q1", "S1", "O1");
  }

  @Test
  void 한국_출발이면_같은_묶음_안에서_한국_항공사가_먼저고_항공사를_번갈아_고른다() {
    List<FlightOffer> offers =
        List.of(
            // Duffel 테스트 데이터처럼 Hahn Air(HR)가 제주항공 편을 같은 운임으로 판다.
            sold("HR", "Hahn Air", "7C1101", "300", DEPARTURE.atTime(8, 0)),
            sold("HR", "Hahn Air", "7C1103", "300", DEPARTURE.atTime(10, 0)),
            sold("HR", "Hahn Air", "7C1105", "300", DEPARTURE.atTime(12, 0)),
            roundTrip("KE701", "400", DEPARTURE.atTime(9, 0), RETURN),
            roundTrip("KE703", "420", DEPARTURE.atTime(14, 0), RETURN),
            sold("OZ", "Asiana Airlines", "OZ101", "410", DEPARTURE.atTime(11, 0)),
            sold("NH", "All Nippon Airways", "NH861", "200", DEPARTURE.atTime(13, 0)),
            sold("NH", "All Nippon Airways", "NH863", "250", DEPARTURE.atTime(15, 0)));

    List<FlightPick> picks = ranker.rankFlights(offers, criteria());

    assertThat(picks)
        .extracting(ResultRankerTest::number)
        .containsExactly("7C1101", "KE701", "OZ101", "NH861", "7C1103", "KE703", "NH863", "7C1105");
    // 판매사는 Hahn Air지만 화면 항공사는 실제로 타는 제주항공이다.
    assertThat(picks.getFirst().offer().displayCarrier().code()).isEqualTo("7C");
  }

  @Test
  void 한국_출발이_아니면_한국_항공사를_앞에_두지_않는다() {
    List<FlightOffer> offers =
        List.of(
            roundTrip("KE701", "400", DEPARTURE.atTime(9, 0), RETURN),
            sold("NH", "All Nippon Airways", "NH861", "200", DEPARTURE.atTime(13, 0)));

    assertThat(ranker.rankFlights(offers, criteria()))
        .extracting(ResultRankerTest::number)
        .containsExactly("KE701", "NH861");
    assertThat(ranker.rankFlights(offers, departingFrom("OSA", "SEL")))
        .extracting(ResultRankerTest::number)
        .containsExactly("NH861", "KE701");
  }

  @Test
  void 한국_출발이면_왕복_모두_한국_항공사인_일정이_한쪽만_한국_항공사인_일정보다_먼저다() {
    List<FlightOffer> offers =
        List.of(
            // 에어서울로 가서 ZIPAIR로 돌아온다. 가는 편 첫 구간만 보면 한국 항공사로 보인다.
            mixed("RS277", "ZG43", "350", DEPARTURE.atTime(10, 0)),
            sold("ZG", "ZIPAIR", "ZG41", "300", DEPARTURE.atTime(11, 0)),
            roundTrip("KE701", "500", DEPARTURE.atTime(9, 0), RETURN));

    assertThat(ranker.rankFlights(offers, criteria()))
        .extracting(ResultRankerTest::number)
        .containsExactly("KE701", "RS277", "ZG41");
    // 한국 출발이 아니면 싼 순 그대로다.
    assertThat(ranker.rankFlights(offers, departingFrom("OSA", "SEL")))
        .extracting(ResultRankerTest::number)
        .containsExactly("ZG41", "RS277", "KE701");
  }

  @Test
  void 파라타항공도_한국_항공사로_앞에_둔다() {
    // 마이리얼트립 검색에서 나온 파라타항공(WE) 인천-나리타 편. 2025년에 재취항한 한국 항공사다.
    List<FlightOffer> offers =
        List.of(
            sold("NH", "All Nippon Airways", "NH861", "200", DEPARTURE.atTime(13, 0)),
            sold("WE", "Parata Air", "WE101", "300", DEPARTURE.atTime(11, 0)));

    assertThat(ranker.rankFlights(offers, criteria()))
        .extracting(ResultRankerTest::number)
        .containsExactly("WE101", "NH861");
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
  void 환율이_없는_통화의_항공은_빼고_나머지로_순위를_정한다() {
    // 고정 환율은 USD만 있다. 바트 요금은 비교할 수 없어 빼고, 검색은 실패하지 않는다.
    List<FlightPick> picks =
        ranker.rankFlights(
            List.of(
                flight("TG", new Money(500_000, "THB"), "TG659", LocalTime.of(8, 0)),
                flight("KE", "300", "KE703", LocalTime.of(9, 0)),
                flight("OZ", "250", "OZ112", LocalTime.of(10, 0))),
            criteria());

    assertThat(picks)
        .extracting(ResultRankerTest::number)
        .containsExactlyInAnyOrder("KE703", "OZ112");
    assertThat(picks)
        .extracting(FlightPick::priceKrw)
        .allMatch(p -> Money.KRW.equals(p.currency()));
  }

  @Test
  void 공동운항_편명으로_판_같은_비행기는_하나만_남기고_값이_같으면_운항사_편명을_남긴다() {
    LocalDateTime departs = DEPARTURE.atTime(9, 0);
    FlightOffer operated = roundTrip("KE703", "300", departs, RETURN);
    FlightOffer codeshare = codeshare("JL5256", "300", departs);
    FlightOffer cheaperCodeshare = codeshare("JL5256", "290", departs);

    assertThat(ranker.rankFlights(List.of(codeshare, operated), criteria()))
        .extracting(p -> p.offer().offerId())
        .containsExactly("off_KE703");
    assertThat(ranker.matchingFlightCount(List.of(codeshare, operated), criteria())).isEqualTo(1);

    List<FlightPick> cheaper = ranker.rankFlights(List.of(operated, cheaperCodeshare), criteria());
    assertThat(cheaper).extracting(p -> p.offer().offerId()).containsExactly("off_JL5256");
    // 일본항공 편명이어도 대한항공이 운항하면 대한항공으로 보여 준다.
    assertThat(cheaper.getFirst().offer().displayCarrier())
        .isEqualTo(new Carrier("KE", "Korean Air"));
  }

  @Test
  void 운항_항공사를_주지_않는_공급사가_판_공동운항_편도_같은_비행기로_합치고_운항_항공사로_보여_준다() {
    LocalDateTime departs = DEPARTURE.atTime(9, 0);
    // Duffel은 "JL5256, 운항 대한항공"으로 팔고, Kiwi.com은 운항 항공사 없이 "JL5256"으로만 판다.
    FlightOffer duffel = codeshare("JL5256", "300", departs);
    FlightOffer kiwi = mixed("JL5256", "JL5256R", "290", departs);
    FlightOffer foreign = sold("NH", "All Nippon Airways", "NH861", "200", DEPARTURE.atTime(11, 0));

    List<FlightPick> picks = ranker.rankFlights(List.of(duffel, kiwi, foreign), criteria());

    // 더 싼 Kiwi.com 쪽 하나만 남는다. 대한항공이 운항하니 더 싼 외국 항공사보다 앞이다.
    assertThat(picks)
        .extracting(p -> p.offer().source() + " " + number(p))
        .containsExactly("KIWI JL5256", "DUFFEL_TEST NH861");
    assertThat(picks.getFirst().offer().displayCarrier())
        .isEqualTo(new Carrier("KE", "Korean Air"));
    assertThat(ranker.matchingFlightCount(List.of(kiwi, duffel), criteria())).isEqualTo(1);
  }

  @Test
  void 운항_항공사는_편명_출발_시각_구간이_모두_같은_구간에만_채운다() {
    LocalDateTime departs = DEPARTURE.atTime(9, 0);
    FlightOffer known = codeshare("JL5256", "300", departs);
    FlightOffer sameFlight = mixed("JL5256", "JL5256R", "290", departs);
    // 가는 편만 하루 늦다. 오는 편은 같은 비행기다.
    FlightOffer laterOutbound = mixed("JL5256", "JL5256R", "280", departs.plusDays(1));

    List<FlightOffer> filled =
        ResultRanker.fillOperators(List.of(known, sameFlight, laterOutbound));

    assertThat(filled.get(0)).isSameAs(known);
    assertThat(operators(filled.get(1))).containsExactly("KE", "KE");
    assertThat(operators(filled.get(2))).containsExactly(null, "KE");
    assertThat(filled.get(1).offerId()).isEqualTo(sameFlight.offerId());
    assertThat(filled.get(1).price()).isEqualTo(sameFlight.price());

    // 아무도 운항 항공사를 모르면 그대로 둔다.
    List<FlightOffer> unknown = List.of(sameFlight, laterOutbound);
    assertThat(ResultRanker.fillOperators(unknown)).isSameAs(unknown);
  }

  @Test
  void 운항_항공사를_채워도_조회_시각을_잃지_않는다() {
    LocalDateTime departs = DEPARTURE.atTime(9, 0);
    Instant fetchedAt = Instant.parse("2026-11-27T22:00:00Z");
    FlightOffer known = codeshare("JL5256", "300", departs);
    FlightOffer cached = mixed("JL5256", "JL5256R", "290", departs).withFetchedAt(fetchedAt);

    List<FlightOffer> filled = ResultRanker.fillOperators(List.of(known, cached));

    assertThat(operators(filled.get(1))).containsExactly("KE", "KE");
    assertThat(filled.get(1).fetchedAt()).isEqualTo(fetchedAt);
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
        ranker
            .rankStays(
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
                Set.of(),
                notes)
            .top();

    assertThat(picked).extracting(c -> c.offer().hotelId()).containsExactly("H1", "H2", "H3");
    assertThat(notes).isEmpty();
  }

  @Test
  void 환율이_없는_통화의_숙소는_뺀다() {
    List<StayChoice> picked =
        ranker
            .rankStays(
                List.of(
                    stay("H1", new Money(9_000_000, "THB"), 9.9, 500), // 환율 없음
                    stay("H2", 250_000, 8.5, 50),
                    stay("H3", new Money(10_000, "USD"), 8.0, 60), // 100달러 = 140,000원
                    stay("H4", 120_000, 6.0, 40)),
                Money.krw(140_000),
                null,
                null,
                Set.of(),
                notes)
            .top();

    assertThat(picked).extracting(c -> c.offer().hotelId()).doesNotContain("H1");
    assertThat(picked).extracting(c -> c.offer().hotelId()).containsExactly("H2", "H3", "H4");
    assertThat(picked)
        .filteredOn(c -> c.offer().hotelId().equals("H3"))
        .extracting(StayChoice::priceKrw)
        .containsExactly(Money.krw(140_000));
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

    assertThat(ranker.rankStays(offers, flight, 600_000L, null, Set.of(), notes).top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H2", "H3", "H4");
    assertThat(ranker.rankStays(offers, flight, 300_000L, null, Set.of(), notes).top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H4", "H3", "H2");
    assertThat(notes).isEmpty();

    assertThat(ranker.rankStays(offers, flight, 100_000L, null, Set.of(), notes).top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H4", "H3", "H2");
    assertThat(notes).containsExactly("항공과 합쳐 예산 안에 드는 숙소가 없어 예산을 넘는 숙소를 싼 순서로 골랐습니다.");
  }

  @Test
  void 모두_예산을_넘으면_앞_항공과_겹쳐도_가장_싼_숙소가_먼저고_더보기도_싼_순이다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 500_000, 9.5, 100),
            stay("H2", 300_000, 8.0, 100),
            stay("H3", 200_000, 7.5, 100),
            stay("H4", 150_000, 7.0, 100),
            stay("H5", 400_000, 9.0, 100));

    ResultRanker.StayRanking ranking =
        ranker.rankStays(offers, Money.krw(140_000), 100_000L, null, Set.of("H4", "H3"), notes);

    assertThat(ranking.top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H4", "H3", "H2");
    assertThat(ranking.more()).extracting(c -> c.offer().hotelId()).containsExactly("H5", "H1");
  }

  @Test
  void 리뷰_점수를_넘는_숙소가_없으면_점수_조건_없이_고르고_안내한다() {
    List<StayChoice> picked =
        ranker
            .rankStays(
                List.of(stay("H1", 300_000, 8.0, 100), stay("H2", 200_000, 7.0, 100)),
                Money.krw(140_000),
                null,
                9.0,
                Set.of(),
                notes)
            .top();

    assertThat(picked).hasSize(2);
    assertThat(notes).containsExactly("리뷰 점수 9.0점 이상인 숙소가 없어 점수 조건 없이 골랐습니다.");
  }

  @Test
  void 앞_항공이_추천한_숙소는_빼고_고르고_모자라면_다시_넣는다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 300_000, 9.5, 100),
            stay("H2", 280_000, 9.0, 100),
            stay("H3", 200_000, 8.5, 100),
            stay("H4", 150_000, 8.0, 100),
            stay("H5", 100_000, 7.0, 100));
    Money flight = Money.krw(140_000);

    StayRanking some = ranker.rankStays(offers, flight, null, null, Set.of("H1", "H2"), notes);
    assertThat(some.top()).extracting(c -> c.offer().hotelId()).containsExactly("H3", "H4", "H5");
    assertThat(some.more()).extracting(c -> c.offer().hotelId()).containsExactly("H1", "H2");

    StayRanking most =
        ranker.rankStays(offers, flight, null, null, Set.of("H1", "H2", "H3", "H4"), notes);
    // 평점 자리 2곳 중 하나는 새 숙소 H5가 썼다. 다시 넣는 숙소에서는 평점 1위 H1, 그다음은 가장 싼 H4다.
    assertThat(most.top()).extracting(c -> c.offer().hotelId()).containsExactly("H5", "H1", "H4");
    assertThat(most.more()).extracting(c -> c.offer().hotelId()).containsExactly("H2", "H3");
    assertThat(notes).isEmpty();
  }

  @Test
  void 예산은_숙소_다양성보다_앞선다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 500_000, 9.5, 100), // 항공과 합치면 예산 넘음
            stay("H2", 300_000, 8.0, 100),
            stay("H3", 200_000, 7.5, 100),
            stay("H4", 150_000, 7.0, 100));

    StayRanking ranking =
        ranker.rankStays(offers, Money.krw(140_000), 600_000L, null, Set.of("H2", "H3"), notes);

    assertThat(ranking.top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H4", "H2", "H3");
    assertThat(ranking.more()).extracting(c -> c.offer().hotelId()).containsExactly("H1");
  }

  @Test
  void 예산을_말하지_않아도_겹치지_않으려고_지나치게_비싼_숙소를_추천하지는_않는다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 100_000, 9.0, 100),
            stay("H2", 110_000, 8.5, 100),
            stay("H3", 120_000, 8.0, 100),
            stay("H4", 1_000_000, 9.5, 100)); // 중앙값(115,000원)의 2배가 넘음

    StayRanking ranking =
        ranker.rankStays(offers, Money.krw(140_000), null, null, Set.of("H1", "H2", "H3"), notes);

    // 앞 항공과 모두 겹쳐도 먼저 볼 곳에서 고른다. 비싼 곳은 더보기에서 볼 수 있다.
    assertThat(ranking.top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H1", "H2", "H3");
    assertThat(ranking.more()).extracting(c -> c.offer().hotelId()).containsExactly("H4");
  }

  @Test
  void 예산을_말하지_않으면_중앙값의_2배가_넘는_숙소는_평점이_높아도_추천하지_않는다() {
    List<StayOffer> offers =
        List.of(
            stay("H1", 2_000_000, 9.9, 100),
            stay("H2", 200_000, 8.0, 100),
            stay("H3", 150_000, 7.5, 100),
            stay("H4", 100_000, 7.0, 100),
            stay("H5", 120_000, 6.5, 100));
    Money flight = Money.krw(140_000);

    StayRanking noBudget = ranker.rankStays(offers, flight, null, null, Set.of(), notes);
    assertThat(noBudget.top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H2", "H3", "H4");
    // 더보기에서는 볼 수 있다. 먼저 볼 곳(평점 순) 다음에 싼 순이다.
    assertThat(noBudget.more()).extracting(c -> c.offer().hotelId()).containsExactly("H5", "H1");

    StayRanking richBudget = ranker.rankStays(offers, flight, 10_000_000L, null, Set.of(), notes);
    assertThat(richBudget.top())
        .extracting(c -> c.offer().hotelId())
        .containsExactly("H1", "H2", "H4");
    assertThat(notes).isEmpty();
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

    RankedResults results = ranker.assemble(picks, staysByDates, criteria(), StayTaste.NONE);

    List<RankedFlight> flights = results.flights();
    // 한국 출발이라 대한항공이 더 비싸도 같은 묶음의 전일본공수보다 앞이다.
    assertThat(flights)
        .extracting(f -> number(f.candidate().offer()))
        .containsExactly("KE1", "NH1", "JL1");
    assertThat(flights).extracting(RankedFlight::key).containsExactly("F1", "F2", "F3");
    assertThat(flights).extracting(RankedFlight::rank).containsExactly(1, 2, 3);
    assertThat(flights)
        .extracting(RankedFlight::tag)
        .containsExactly(ResultRanker.TAG_RECOMMENDED, null, ResultRanker.TAG_CHEAPEST);
    assertThat(results.moreFlights()).isEmpty();

    assertThat(flights.get(0).stays())
        .extracting(RankedStay::key)
        .containsExactly("S1", "S2", "S3");
    // 같은 일정의 숙소가 3곳뿐이라 앞 항공과 겹친다.
    assertThat(flights.get(1).stays())
        .extracting(RankedStay::key)
        .containsExactly("S1", "S2", "S3");
    assertThat(flights.get(0).stays())
        .extracting(RankedStay::tag)
        .containsExactly(ResultRanker.TAG_RECOMMENDED, null, ResultRanker.TAG_CHEAPEST);
    // 다음 날 일정은 같은 호텔(H1)이라도 날짜가 달라 다른 후보다. 앞 항공들이 추천한 H1은 뒤로 간다.
    assertThat(flights.get(2).stays()).extracting(RankedStay::key).containsExactly("S4", "S5");
    assertThat(flights.get(2).stays())
        .extracting(s -> s.candidate().offer().hotelId())
        .containsExactly("H7", "H1");
    assertThat(flights.get(2).stays()).allMatch(s -> s.dates().equals(NEXT_DAY));
    assertThat(flights).allMatch(f -> f.moreStays().isEmpty());
    assertThat(results.distinctStays()).hasSize(5);

    assertThat(results.widenedDays()).isEqualTo(1);
    assertThat(results.notes()).containsExactly("요청한 날짜·시간대에 맞는 항공편이 적어 앞뒤 1일 항공편도 함께 골랐습니다.");

    CandidateSelector.Candidates forAgent = results.forAgent();
    assertThat(forAgent.flights()).extracting(f -> f.key()).containsExactly("F1", "F2");
    assertThat(forAgent.stays()).extracting(s -> s.key()).containsExactly("S1", "S2", "S3");
  }

  @Test
  void 추천_3건_다음에_더보기_항공_10건과_항공마다_더보기_숙소_7곳을_붙인다() {
    List<FlightOffer> offers = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      offers.add(
          roundTrip(
              "KE" + (701 + 2 * i),
              String.valueOf(300 + 10 * i),
              DEPARTURE.atTime(6, 0).plusMinutes(40L * i),
              RETURN));
    }
    List<StayOffer> stays = new ArrayList<>();
    for (int i = 1; i <= 12; i++) {
      stays.add(stay("H" + i, 100_000 + 10_000L * i, 7.0 + 0.2 * i, 100));
    }

    RankedResults results =
        ranker.assemble(
            ranker.rankFlights(offers, criteria()),
            Map.of(REQUESTED, stays),
            criteria(),
            StayTaste.NONE);

    assertThat(results.flights()).extracting(RankedFlight::key).containsExactly("F1", "F2", "F3");
    assertThat(results.flights())
        .extracting(RankedFlight::tag)
        .containsExactly(ResultRanker.TAG_RECOMMENDED, null, null);
    List<RankedFlight> more = results.moreFlights();
    assertThat(more).hasSize(ResultRanker.MORE_FLIGHTS);
    assertThat(more)
        .extracting(RankedFlight::key)
        .containsExactlyElementsOf(IntStream.rangeClosed(4, 13).mapToObj(i -> "F" + i).toList());
    assertThat(more)
        .extracting(RankedFlight::rank)
        .containsExactlyElementsOf(IntStream.rangeClosed(4, 13).boxed().toList());
    assertThat(more).extracting(RankedFlight::tag).containsOnlyNulls();
    // 더보기도 같은 순서(싼 순)를 이어 간다.
    assertThat(more.getFirst().candidate().offer().offerId()).isEqualTo("off_KE707");

    // 추천 숙소는 앞 항공들과 겹치지 않게 고른다(후보 12곳이면 4번째 항공까지).
    List<RankedFlight> all = results.allFlights();
    Set<String> seen = new HashSet<>();
    for (RankedFlight flight : all.subList(0, 4)) {
      for (RankedStay stay : flight.stays()) {
        assertThat(seen.add(stay.candidate().offer().hotelId())).isTrue();
      }
    }
    assertThat(all.getFirst().stays())
        .extracting(s -> s.candidate().offer().hotelId())
        .containsExactly("H12", "H11", "H1");
    assertThat(all.get(1).stays())
        .extracting(s -> s.candidate().offer().hotelId())
        .containsExactly("H10", "H9", "H2");

    // 더보기 숙소는 추천 3곳을 뺀 나머지 평점 순 최대 7곳. 번호는 4부터, 태그는 없다.
    List<RankedStay> moreStays = all.getFirst().moreStays();
    assertThat(moreStays)
        .extracting(s -> s.candidate().offer().hotelId())
        .containsExactly("H10", "H9", "H8", "H7", "H6", "H5", "H4");
    assertThat(moreStays).extracting(RankedStay::rank).containsExactly(4, 5, 6, 7, 8, 9, 10);
    assertThat(moreStays).extracting(RankedStay::tag).containsOnlyNulls();
    assertThat(all).allMatch(f -> f.moreStays().size() == ResultRanker.MORE_STAYS);
    // 일정이 같으니 같은 호텔은 같은 후보다.
    assertThat(results.distinctStays()).hasSize(12);
    assertThat(results.widenedDays()).isZero();
    assertThat(results.notes()).isEmpty();
  }

  @Test
  void AI에게는_일정이_같은_항공_8건과_추천_더보기_취향_숙소를_넘기고_화면_순위는_그대로다() {
    List<FlightOffer> offers = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      offers.add(
          roundTrip(
              "KE" + (701 + 2 * i),
              String.valueOf(300 + 10 * i),
              DEPARTURE.atTime(6, 0).plusMinutes(40L * i),
              RETURN));
    }
    // 온천 료칸은 평점이 낮아 추천 · 더보기에 들지 못한다. 하나는 예산을 넘는다.
    List<StayOffer> stays = new ArrayList<>();
    for (int i = 1; i <= 60; i++) {
      stays.add(stay("H" + i, 200_000 + 1_000L * i, 8.0 + 0.01 * i, 100));
    }
    stays.add(named(stay("R1", 300_000, 7.5, 100), "숲 온천 료칸"));
    stays.add(named(stay("R2", 5_000_000, 7.6, 100), "궁전 온천 료칸"));
    SearchCriteria criteria = criteria(2_000_000L, null, null, null);
    StayTaste taste = StayTaste.of(criteria, List.of(TravelInterest.RELAXATION));
    List<FlightPick> picks = ranker.rankFlights(offers, criteria);

    RankedResults plain =
        ranker.assemble(picks, Map.of(REQUESTED, stays), criteria, StayTaste.NONE);
    RankedResults results = ranker.assemble(picks, Map.of(REQUESTED, stays), criteria, taste);

    assertThat(results.tasteStays()).extracting(s -> s.offer().hotelId()).containsExactly("R1");
    CandidateSelector.Candidates forAgent = results.forAgent();
    assertThat(forAgent.flights()).hasSize(ResultRanker.AGENT_FLIGHTS);
    RankedFlight top = results.flights().getFirst();
    List<String> shown =
        Stream.concat(top.stays().stream(), top.moreStays().stream()).map(RankedStay::key).toList();
    assertThat(shown).hasSize(10);
    assertThat(forAgent.stays()).hasSize(11);
    assertThat(forAgent.stays().subList(0, 10)).extracting(s -> s.key()).isEqualTo(shown);
    assertThat(forAgent.stays().getLast()).isEqualTo(results.tasteStays().getFirst());
    // agent는 두 자리 key까지만 받는다.
    assertThat(forAgent.stays()).allMatch(s -> s.key().matches("S[0-9]{1,2}"));

    assertThat(hotels(results)).isEqualTo(hotels(plain));
    assertThat(results.distinctStays())
        .noneMatch(s -> s.candidate().offer().hotelId().startsWith("R"));
  }

  @Test
  void 예산을_말하지_않으면_비싼_숙소도_취향_후보가_된다() {
    List<StayOffer> stays = new ArrayList<>();
    for (int i = 1; i <= 12; i++) {
      stays.add(stay("H" + i, 100_000 + 1_000L * i, 8.0, 100));
    }
    stays.add(named(stay("R1", 900_000, 9.5, 100), "궁전 온천 료칸"));
    List<FlightPick> picks =
        ranker.rankFlights(
            List.of(roundTrip("KE1", "300", DEPARTURE.atTime(9, 0), RETURN)), criteria());

    RankedResults results =
        ranker.assemble(
            picks,
            Map.of(REQUESTED, stays),
            criteria(),
            StayTaste.of(criteria(), List.of(TravelInterest.RELAXATION)));

    assertThat(results.tasteStays()).extracting(s -> s.offer().hotelId()).containsExactly("R1");
  }

  /** 항공마다 보이는 숙소를 순서대로. */
  private static List<List<String>> hotels(RankedResults results) {
    return results.allFlights().stream()
        .map(f ->
            Stream.concat(f.stays().stream(), f.moreStays().stream())
                .map(s -> s.candidate().offer().hotelId())
                .toList())
        .toList();
  }

  private static StayOffer named(StayOffer offer, String name) {
    return new StayOffer(
        offer.source(),
        offer.hotelId(),
        offer.offerId(),
        name,
        offer.stars(),
        offer.reviewScore(),
        offer.reviewCount(),
        offer.address(),
        offer.latitude(),
        offer.longitude(),
        offer.roomName(),
        offer.boardType(),
        offer.boardName(),
        offer.refundable(),
        offer.taxesIncluded(),
        offer.price(),
        null,
        null);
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
            picks,
            Map.of(REQUESTED, List.of(stay("H1", 300_000, 9.0, 100))),
            criteria(),
            StayTaste.NONE);

    assertThat(results.flights()).extracting(RankedFlight::key).containsExactly("F1", "F2");
    assertThat(results.flights()).extracting(RankedFlight::rank).containsExactly(1, 2);
    assertThat(results.widenedDays()).isZero();
    assertThat(results.notes()).containsExactly("일정에 맞는 숙소가 없는 항공편은 뺐습니다.");

    assertThat(ranker.assemble(picks, Map.of(), criteria(), StayTaste.NONE).flights()).isEmpty();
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

  /** 대한항공이 파는 직항 왕복. 오는 편은 {@code returns} 10:00 출발. */
  private static FlightOffer roundTrip(
      String number, String usd, LocalDateTime departs, LocalDate returns) {
    return sold("KE", "Korean Air", number, usd, departs, returns);
  }

  /** {@code owner}가 파는 직항 왕복. 오는 편은 요청한 귀국일 10:00 출발. */
  private static FlightOffer sold(
      String owner, String ownerName, String number, String usd, LocalDateTime departs) {
    return sold(owner, ownerName, number, usd, departs, RETURN);
  }

  private static FlightOffer sold(
      String owner,
      String ownerName,
      String number,
      String usd,
      LocalDateTime departs,
      LocalDate returns) {
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        owner,
        ownerName,
        Money.fromDecimal(new BigDecimal(usd), "USD"),
        null,
        List.of(
            slice("GMP", "KIX", number, departs, Duration.ofMinutes(110)),
            slice("KIX", "GMP", number + "R", returns.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }

  /**
   * 가는 편({@code out})과 오는 편({@code back})을 다른 항공사가 띄우는 직항 왕복. Kiwi.com처럼 편도 둘을 묶어 판다. 오는 편은 요청한 귀국일
   * 10:00 출발.
   */
  private static FlightOffer mixed(String out, String back, String usd, LocalDateTime departs) {
    return new FlightOffer(
        "KIWI",
        "off_" + out,
        null,
        null,
        Money.fromDecimal(new BigDecimal(usd), "USD"),
        null,
        List.of(
            slice("GMP", "KIX", out, departs, Duration.ofMinutes(110)),
            slice("KIX", "GMP", back, RETURN.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }

  /** 일본항공 편명으로 파는, 대한항공이 운항하는 직항 왕복({@link #roundTrip}과 같은 비행기). */
  private static FlightOffer codeshare(String number, String usd, LocalDateTime departs) {
    LocalDateTime back = RETURN.atTime(10, 0);
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        "JL",
        "Japan Airlines",
        Money.fromDecimal(new BigDecimal(usd), "USD"),
        null,
        List.of(
            new FlightSlice(
                "GMP",
                "KIX",
                departs,
                departs.plusMinutes(110),
                Duration.ofMinutes(110),
                List.of(
                    new FlightSegment(
                        number,
                        "JL",
                        "Japan Airlines",
                        "KE",
                        "Korean Air",
                        "GMP",
                        "KIX",
                        departs,
                        departs.plusMinutes(110)))),
            new FlightSlice(
                "KIX",
                "GMP",
                back,
                back.plusMinutes(115),
                Duration.ofMinutes(115),
                List.of(
                    new FlightSegment(
                        number + "R",
                        "JL",
                        "Japan Airlines",
                        "KE",
                        "Korean Air",
                        "KIX",
                        "GMP",
                        back,
                        back.plusMinutes(115))))),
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

  /** 기본 조건({@link SearchFixtures#criteria()})에서 출발 · 도착 도시만 바꾼다. */
  private static SearchCriteria departingFrom(String origin, String destination) {
    CityCatalog cities = new CityCatalog();
    SearchCriteria base = criteria();
    return new SearchCriteria(
        cities.byCode(origin).orElseThrow(),
        cities.byCode(destination).orElseThrow(),
        base.departureDate(),
        base.returnDate(),
        base.adults(),
        base.budgetKrw(),
        base.minReviewScore(),
        base.departurePeriod(),
        base.departureTimeFrom(),
        base.departureTimeTo(),
        base.purpose(),
        base.coreTravelGoal(),
        base.desiredSatisfaction(),
        base.accommodationPreferences(),
        base.assumptions());
  }

  /** 모든 구간의 운항 항공사 코드. 모르면 null. */
  private static List<String> operators(FlightOffer offer) {
    return offer.slices().stream()
        .flatMap(slice -> slice.segments().stream())
        .map(FlightSegment::operatingCarrierCode)
        .toList();
  }

  private static String number(FlightPick pick) {
    return number(pick.offer());
  }

  private static String number(FlightOffer offer) {
    return offer.slices().getFirst().segments().getFirst().flightNumber();
  }
}
