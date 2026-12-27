package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.ignav.IgnavFlightSearchClient;
import com.trupass.core.domain.search.client.kiwi.KiwiFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripFlightSearchClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripStaySearchClient;
import com.trupass.core.domain.search.client.serpapi.SerpApiStaySearchClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SearchResponseMapperTest {

  @Test
  void 편명은_항공사_코드와_숫자_사이를_띄우고_경유는_쉼표로_잇는다() {
    assertThat(SearchResponseMapper.flightNo("NH862")).isEqualTo("NH 862");
    assertThat(SearchResponseMapper.flightNo("KE703,KE5703")).isEqualTo("KE 703, KE 5703");
    assertThat(SearchResponseMapper.flightNo("7C1302")).isEqualTo("7C 1302");
  }

  @Test
  void 형식이_다른_편명은_그대로_두고_비어_있으면_null이다() {
    assertThat(SearchResponseMapper.flightNo("ZZ")).isEqualTo("ZZ");
    assertThat(SearchResponseMapper.flightNo(" ")).isNull();
    assertThat(SearchResponseMapper.flightNo(null)).isNull();
  }

  @Test
  void 예산_차이는_예산이_모자라면_음수다() {
    assertThat(SearchResponseMapper.budgetGap(1_000_000L, 900_000L)).isEqualTo(100_000L);
    assertThat(SearchResponseMapper.budgetGap(1_000_000L, 1_250_000L)).isEqualTo(-250_000L);
    assertThat(SearchResponseMapper.budgetGap(null, 1_250_000L)).isNull();
  }

  @Test
  void 조식은_식사_코드나_이름으로_판단한다() {
    assertThat(SearchResponseMapper.breakfastIncluded(stay("BI", "Breakfast Included"))).isTrue();
    assertThat(SearchResponseMapper.breakfastIncluded(stay("bb", null))).isTrue();
    assertThat(SearchResponseMapper.breakfastIncluded(stay(null, "조식 포함"))).isTrue();
    assertThat(SearchResponseMapper.breakfastIncluded(stay("XX", "Free breakfast"))).isTrue();
    assertThat(SearchResponseMapper.breakfastIncluded(stay("RO", "Room Only"))).isFalse();
    assertThat(SearchResponseMapper.breakfastIncluded(stay(null, null))).isFalse();
  }

  @Test
  void 순위_태그는_화면에_그대로_쓸_한국어로_준다() {
    assertThat(SearchResponseMapper.tags(ResultRanker.TAG_RECOMMENDED)).containsExactly("추천");
    assertThat(SearchResponseMapper.tags(ResultRanker.TAG_CHEAPEST)).containsExactly("최저가");
    assertThat(SearchResponseMapper.tags(null)).isEmpty();
  }

  @Test
  void 출처는_화면에_보일_이름으로_준다() {
    assertThat(SearchResponseMapper.sourceName(DuffelFlightSearchClient.SOURCE))
        .isEqualTo("Duffel");
    assertThat(SearchResponseMapper.sourceName(LiteApiStaySearchClient.SOURCE))
        .isEqualTo("LiteAPI");
    assertThat(SearchResponseMapper.sourceName(KiwiFlightSearchClient.SOURCE))
        .isEqualTo("Kiwi.com");
    assertThat(SearchResponseMapper.sourceName(MyRealTripFlightSearchClient.SOURCE))
        .isEqualTo("마이리얼트립");
    assertThat(SearchResponseMapper.sourceName(MyRealTripStaySearchClient.SOURCE))
        .isEqualTo("마이리얼트립");
    assertThat(SearchResponseMapper.sourceName(IgnavFlightSearchClient.SOURCE)).isEqualTo("Ignav");
    assertThat(SearchResponseMapper.sourceName("OTHER")).isEqualTo("OTHER");
    assertThat(SearchResponseMapper.sourceName(null)).isNull();
  }

  @Test
  void 데이터_안내는_테스트_샌드박스_요금뿐이면_기존_문장_그대로다() {
    var flights =
        List.of(
            offerFlight("Duffel", List.of(offerStay("LiteAPI")), List.of(offerStay("LiteAPI"))));

    assertThat(SearchResponseMapper.dataNotice(flights, List.of()))
        .isEqualTo(TripRecommendationService.DATA_NOTICE);
    assertThat(SearchResponseMapper.dataNotice(List.of(), List.of()))
        .isEqualTo(TripRecommendationService.DATA_NOTICE);
  }

  @Test
  void 외화를_원화로_바꾼_요금이_있으면_환율_문장을_덧붙인다() {
    var flights = List.of(offerFlight("Duffel", List.of(offerStay("LiteAPI")), List.of()));

    assertThat(SearchResponseMapper.dataNotice(flights, List.of(), List.of(), true))
        .isEqualTo(TripRecommendationService.DATA_NOTICE + " 외화 요금은 환율을 적용해 원화로 바꾼 참고 금액입니다.")
        .endsWith(SearchResponseMapper.FX_NOTICE);
    assertThat(SearchResponseMapper.dataNotice(flights, List.of(), List.of(), false))
        .isEqualTo(TripRecommendationService.DATA_NOTICE);
  }

  @Test
  void 다른_출처_요금이_섞이면_출처_이름을_한_번씩_이름순으로_덧붙인다() {
    // 마이리얼트립은 더보기 숙소에만 있다. 더보기까지 본다.
    var flights =
        List.of(
            offerFlight("Kiwi.com", List.of(offerStay("LiteAPI")), List.of(offerStay("마이리얼트립"))),
            offerFlight("Duffel", List.of(offerStay("LiteAPI")), List.of()),
            offerFlight("Kiwi.com", List.of(), List.of()));

    assertThat(SearchResponseMapper.dataNotice(flights, List.of()))
        .isEqualTo(TripRecommendationService.DATA_NOTICE + " Kiwi.com·마이리얼트립 요금은 조회 시점의 참고 가격입니다.");
  }

  @Test
  void AI_추천에만_있는_숙소의_출처도_안내한다() {
    var flights = List.of(offerFlight("Duffel", List.of(offerStay("LiteAPI")), List.of()));
    var aiStay =
        new SearchResDTO.AiPickStay(
            1L, "마이리얼트립", "h1", "숲 온천 료칸", null, null, null, null, null, null, null, false, null,
            null, null, null, 2, 500_000, null);

    assertThat(SearchResponseMapper.dataNotice(flights, List.of(aiStay)))
        .isEqualTo(TripRecommendationService.DATA_NOTICE + " 마이리얼트립 요금은 조회 시점의 참고 가격입니다.");
  }

  @Test
  void Ignav_요금이_섞이면_참고_가격이라고_덧붙인다() {
    var flights =
        List.of(
            offerFlight("Duffel", List.of(offerStay("LiteAPI")), List.of()),
            offerFlight("Ignav", List.of(offerStay("LiteAPI")), List.of()));

    assertThat(SearchResponseMapper.dataNotice(flights, List.of()))
        .isEqualTo(TripRecommendationService.DATA_NOTICE + " Ignav 요금은 조회 시점의 참고 가격입니다.");
  }

  @Test
  void 구글_호텔_요금이_섞이면_참고_가격이라고_덧붙인다() {
    assertThat(SearchResponseMapper.sourceName(SerpApiStaySearchClient.SOURCE))
        .isEqualTo("Google Hotels(SerpApi)");
    // 숙소가 LiteAPI 와 Google Hotels(SerpApi) 로 섞인 경우
    var mixed =
        List.of(
            offerFlight(
                "Duffel",
                List.of(offerStay("LiteAPI"), offerStay("Google Hotels(SerpApi)")),
                List.of()));
    // LiteAPI 가 실패해 숙소는 모두 Google Hotels(SerpApi) 요금
    var serpOnlyStays =
        List.of(offerFlight("Duffel", List.of(offerStay("Google Hotels(SerpApi)")), List.of()));

    assertThat(SearchResponseMapper.dataNotice(mixed, List.of()))
        .isEqualTo(
            TripRecommendationService.DATA_NOTICE + " Google Hotels(SerpApi) 요금은 조회 시점의 참고 가격입니다.");
    assertThat(SearchResponseMapper.dataNotice(serpOnlyStays, List.of()))
        .isEqualTo(
            "항공은 Duffel 테스트 모드 데이터라 가격이 실제 판매가가 아닙니다. Google Hotels(SerpApi) 요금은 조회 시점의 참고 가격입니다.");
  }

  @Test
  void 데이터_안내는_결과에_든_출처만_말한다() {
    // Duffel 이 실패해 항공은 모두 Kiwi.com 요금이고 숙소는 LiteAPI 요금
    var kiwiFlights =
        List.of(
            offerFlight("Kiwi.com", List.of(offerStay("LiteAPI")), List.of(offerStay("LiteAPI"))));
    // LiteAPI 가 실패해 숙소는 모두 마이리얼트립 요금
    var myRealTripStays = List.of(offerFlight("Duffel", List.of(offerStay("마이리얼트립")), List.of()));
    // 항공 · 숙소 모두 마이리얼트립 요금
    var myRealTripOnly = List.of(offerFlight("마이리얼트립", List.of(offerStay("마이리얼트립")), List.of()));

    assertThat(SearchResponseMapper.dataNotice(kiwiFlights, List.of()))
        .isEqualTo("숙소는 LiteAPI 샌드박스 데이터라 가격이 실제 판매가가 아닙니다. Kiwi.com 요금은 조회 시점의 참고 가격입니다.");
    assertThat(SearchResponseMapper.dataNotice(myRealTripStays, List.of()))
        .isEqualTo("항공은 Duffel 테스트 모드 데이터라 가격이 실제 판매가가 아닙니다. 마이리얼트립 요금은 조회 시점의 참고 가격입니다.");
    assertThat(SearchResponseMapper.dataNotice(myRealTripOnly, List.of()))
        .isEqualTo("마이리얼트립 요금은 조회 시점의 참고 가격입니다.");
  }

  @Test
  void 새_호텔_표시는_추천_자리에서만_판단하고_더보기와_첫_검색은_null이다() {
    SearchStayOffer lp1 = stay("RO", "Room Only");

    // 추천 자리(항공 1–3순위의 숙소 1–3순위): 앞 버전 추천에 없던 호텔이면 true
    assertThat(SearchResponseMapper.offerStay(1, link(3), lp1, Set.of("lp9")).isNew()).isTrue();
    assertThat(SearchResponseMapper.offerStay(3, link(1), lp1, Set.of("lp1")).isNew()).isFalse();
    // 더보기 숙소(4순위부터)와 더보기 항공(4순위부터)의 숙소는 앞 버전 추천과 비교하지 않는다
    assertThat(SearchResponseMapper.offerStay(1, link(4), lp1, Set.of("lp9")).isNew()).isNull();
    assertThat(SearchResponseMapper.offerStay(4, link(1), lp1, Set.of("lp9")).isNew()).isNull();
    // 첫 검색
    assertThat(SearchResponseMapper.offerStay(1, link(1), lp1, null).isNew()).isNull();
  }

  @Test
  void 결과_화면_숙소에_좌표와_주소를_준다() {
    SearchResDTO.OfferStay offer =
        SearchResponseMapper.offerStay(1, link(1), stay("RO", "Room Only"), null);

    assertThat(offer.address()).isEqualTo("Osaka");
    assertThat(offer.latitude()).isEqualTo(34.66);
    assertThat(offer.longitude()).isEqualTo(135.50);
  }

  @Test
  void 위탁_수하물은_개수를_문장으로_쓰고_모르면_null이다() {
    assertThat(SearchResponseMapper.baggage(1)).isEqualTo("위탁 수하물 1개 포함");
    assertThat(SearchResponseMapper.baggage(0)).isEqualTo("위탁 수하물 별도");
    assertThat(SearchResponseMapper.baggage(null)).isNull();
  }

  @Test
  void 무료_취소_기한은_한국_시각으로_쓴다() {
    Instant until = Instant.parse("2026-12-17T03:00:00Z");
    assertThat(SearchResponseMapper.cancelPolicy(true, until)).isEqualTo("12월 17일 12:00까지 무료 취소");
    assertThat(SearchResponseMapper.cancelPolicy(true, null)).isNull();
    assertThat(SearchResponseMapper.cancelPolicy(false, until)).isNull();
    assertThat(SearchResponseMapper.cancelPolicy(null, until)).isNull();
  }

  /** 데이터 안내에 쓰는 출처만 채운 항공. */
  private static SearchResDTO.OfferFlight offerFlight(
      String source, List<SearchResDTO.OfferStay> stays, List<SearchResDTO.OfferStay> moreStays) {
    return new SearchResDTO.OfferFlight(
        1,
        1L,
        source,
        "KE",
        "대한항공",
        "economy",
        2,
        1_000_000L,
        null,
        null,
        List.of(),
        null,
        null,
        null,
        stays,
        List.of(),
        moreStays);
  }

  /** 데이터 안내에 쓰는 출처만 채운 숙소. */
  private static SearchResDTO.OfferStay offerStay(String source) {
    return new SearchResDTO.OfferStay(
        1,
        1L,
        source,
        "h1",
        "Hotel h1",
        3,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        false,
        null,
        null,
        LocalDate.of(2026, 12, 25),
        LocalDate.of(2027, 1, 1),
        7,
        700_000L,
        null,
        null,
        List.of(),
        List.of());
  }

  /** 항공 하나에 붙인 {@code stayRank}순위 숙소 연결. */
  private static SearchFlightStay link(int stayRank) {
    return new SearchFlightStay(1L, 1L, 1L, stayRank, null);
  }

  private static SearchStayOffer stay(String boardType, String boardName) {
    return stay(boardType, boardName, 153_477L, "KRW");
  }

  private static SearchStayOffer stay(
      String boardType, String boardName, long amount, String currency) {
    return new SearchStayOffer(
        1L,
        "S1",
        "LITEAPI_SANDBOX",
        "lp1",
        "offer_lp1",
        "Hotel lp1",
        4,
        new BigDecimal("8.6"),
        120,
        "Osaka",
        34.66,
        135.50,
        "Double Room",
        boardType,
        boardName,
        true,
        2,
        amount,
        currency,
        561_960L,
        Instant.parse("2026-11-28T00:00:00Z"));
  }
}
