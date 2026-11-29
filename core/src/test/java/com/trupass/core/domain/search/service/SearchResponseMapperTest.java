package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import java.math.BigDecimal;
import java.time.Instant;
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
    assertThat(SearchResponseMapper.sourceName("OTHER")).isEqualTo("OTHER");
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
