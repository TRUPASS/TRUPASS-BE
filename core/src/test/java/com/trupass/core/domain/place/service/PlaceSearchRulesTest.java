package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.service.CityCatalog;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 도보 시간 어림, 요청 낱말 표, 근거 사용 범위처럼 작은 규칙들. */
class PlaceSearchRulesTest {

  @Test
  void 도보_시간은_직선거리의_1_3배를_분당_80m로_걷는다고_본다() {
    assertThat(WalkTime.minutes(0)).isEqualTo(1);
    assertThat(WalkTime.minutes(448)).isEqualTo(8); // 448 × 1.3 / 80 = 7.28 → 8분
    assertThat(WalkTime.radiusFor(5)).isEqualTo(307);
    assertThat(WalkTime.distanceText(448.4)).isEqualTo("448m");
    assertThat(WalkTime.distanceText(1234)).isEqualTo("1.2km");
    assertThat(WalkTime.walkText(448)).isEqualTo("도보 약 8분");
    assertThat(PlaceSearchService.km(2000)).isEqualTo("2km");
    assertThat(PlaceSearchService.km(1500)).isEqualTo("1.5km");
    assertThat(PlaceSearchService.km(800)).isEqualTo("800m");
  }

  @Test
  void 거리_표기는_JVM_로캘과_상관없이_점을_쓴다() {
    java.util.Locale original = java.util.Locale.getDefault();
    try {
      java.util.Locale.setDefault(java.util.Locale.FRANCE);
      assertThat(WalkTime.distanceText(1234)).isEqualTo("1.2km");
      assertThat(PlaceSearchService.km(1500)).isEqualTo("1.5km");
    } finally {
      java.util.Locale.setDefault(original);
    }
  }

  @Test
  void 요청_문장에서_분류_낱말과_일본어_검색어를_찾는다() {
    var keywords = PlaceRequestKeywords.match("미술관과 건축물 탐방, 저녁은 조용한 라멘집");

    assertThat(keywords)
        .extracting(PlaceRequestKeywords.Keyword::word)
        .containsExactly("미술관", "건축", "라멘");
    assertThat(keywords)
        .extracting(PlaceRequestKeywords.Keyword::japanese)
        .containsExactly("美術館", "建築", "ラーメン");
    assertThat(keywords.getFirst().matches("art_museum")).isTrue();
    assertThat(keywords.getFirst().matches("ramen_restaurant")).isFalse();
    assertThat(PlaceRequestKeywords.match("조용한 곳")).isEmpty();
    assertThat(PlaceRequestKeywords.match(null)).isEmpty();
  }

  @Test
  void 긴_낱말을_먼저_찾고_찾은_구간은_다시_보지_않는다() {
    assertThat(PlaceRequestKeywords.match("놀이공원 가고 싶어"))
        .extracting(PlaceRequestKeywords.Keyword::word)
        .containsExactly("놀이공원");
    // 지명 속 낱말(신사이바시의 신사)은 잡지 않는다
    assertThat(PlaceRequestKeywords.match("신사이바시에서 쇼핑"))
        .extracting(PlaceRequestKeywords.Keyword::word)
        .containsExactly("쇼핑");
    // 뜻이 여럿인 "양식"은 표에 없다(건축 양식)
    assertThat(PlaceRequestKeywords.match("일본 전통 건축 양식"))
        .extracting(PlaceRequestKeywords.Keyword::word)
        .containsExactly("건축");
  }

  @Test
  void 분류는_밑줄로_나뉜_조각_단위로_맞춘다() {
    var bar = PlaceRequestKeywords.match("술집").getFirst();
    assertThat(bar.matches("sake_bar")).isTrue();
    assertThat(bar.matches("bar")).isTrue();
    assertThat(bar.matches("barbecue_restaurant")).isFalse();

    var izakaya = PlaceRequestKeywords.match("이자카야").getFirst();
    assertThat(izakaya.matches("sake_bar")).isTrue();
    assertThat(izakaya.matches("pub")).isTrue();
    assertThat(izakaya.matches("irish_pub")).isFalse();

    var shrine = PlaceRequestKeywords.match("신사 추천").getFirst();
    assertThat(shrine.matches("shinto_shrine")).isTrue();
    assertThat(shrine.matches("christian_place_of_worship")).isFalse();

    var park = PlaceRequestKeywords.match("공원").getFirst();
    assertThat(park.matches("park")).isTrue();
    assertThat(park.matches("botanical_garden")).isTrue();
    assertThat(park.matches("amusement_park")).isFalse();
    assertThat(park.matches("beer_garden")).isFalse();
  }

  @Test
  void 타베로그_레딧_네이버_SNS_근거는_링크만_쓴다() {
    assertThat(PlaceSourcePolicy.usageOf("tabelog.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("s.tabelog.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("m.blog.naver.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("reddit.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("instagram.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf(null)).isEqualTo("LINK_ONLY");
    // 끝에 점이 붙은 호스트(FQDN 표기)도 같은 도메인으로 본다
    assertThat(PlaceSourcePolicy.usageOf("tabelog.com.")).isEqualTo("LINK_ONLY");
    assertThat(
            com.trupass.core.domain.place.client.dto.PlaceClientResDTO.hostOf(
                "https://www.tabelog.com./tokyo/x"))
        .isEqualTo("tabelog.com");
    assertThat(PlaceSourcePolicy.usageOf("japan-guide.com")).isEqualTo("AI_INPUT");
    // 이름에 같은 글자가 들어 있을 뿐인 다른 도메인은 막지 않는다.
    assertThat(PlaceSourcePolicy.usageOf("nottabelog.com")).isEqualTo("AI_INPUT");
  }

  @Test
  void 한국어_검색어는_체험_문장이_길어도_가장_최근_수정_요청을_남긴다() {
    String longRequest = "미술관".repeat(80); // 240자
    PlaceSearchService.PlaceQuery query =
        new PlaceSearchService.PlaceQuery(
            "TYO",
            35.7,
            139.7,
            longRequest,
            List.of("오래된 요청", "조용한 곳 위주로"),
            null,
            3,
            null,
            true,
            false,
            false,
            null);

    String text = PlaceSearchService.webRequest(query);

    assertThat(text).hasSizeLessThanOrEqualTo(200).endsWith(" 조용한 곳 위주로").startsWith("미술관");
    assertThat(text).doesNotContain("오래된 요청");
    // 수정 요청이 없으면 체험 문장만 200자까지
    assertThat(
            PlaceSearchService.webRequest(
                new PlaceSearchService.PlaceQuery(
                    "TYO",
                    35.7,
                    139.7,
                    longRequest,
                    List.of(),
                    null,
                    3,
                    null,
                    true,
                    false,
                    false,
                    null)))
        .hasSize(200);
    // 수정 요청 하나가 200자를 넘으면 그것만 200자까지
    assertThat(
            PlaceSearchService.webRequest(
                new PlaceSearchService.PlaceQuery(
                    "TYO",
                    35.7,
                    139.7,
                    longRequest,
                    List.of("가".repeat(250)),
                    null,
                    3,
                    null,
                    true,
                    false,
                    false,
                    null)))
        .isEqualTo("가".repeat(200));
  }

  @Test
  void 일본_밖_도시는_일본어_없이_한국어와_영어로_찾는다() {
    CityCatalog.City danang = new CityCatalog().byCode("DAD").orElseThrow();

    List<PlaceSearchService.SearchQuery> queries =
        PlaceSearchService.queries(
            query("DAD", "미술관 위주로"), danang, null, PlaceRequestKeywords.match("미술관 위주로"));

    assertThat(queries)
        .containsExactly(
            new PlaceSearchService.SearchQuery("다낭 미술관 위주로", "ko", true),
            new PlaceSearchService.SearchQuery("다낭 가볼만한 곳", "ko", false),
            new PlaceSearchService.SearchQuery("다낭 맛집", "ko", false),
            new PlaceSearchService.SearchQuery("Da Nang art museum recommended", "en", true),
            new PlaceSearchService.SearchQuery("Da Nang things to do", "en", false),
            new PlaceSearchService.SearchQuery("Da Nang best local food", "en", false));
    assertThat(queries)
        .extracting(PlaceSearchService.SearchQuery::text)
        .noneMatch(text -> text.codePoints().anyMatch(PlaceSearchRulesTest::japaneseOrKanji));
  }

  @Test
  void 요청_낱말이_없으면_영어_요청_검색어는_뺀다() {
    CityCatalog.City danang = new CityCatalog().byCode("DAD").orElseThrow();

    assertThat(PlaceSearchService.queries(query("DAD", ""), danang, null, List.of()))
        .extracting(PlaceSearchService.SearchQuery::text)
        .containsExactly("다낭 가볼만한 곳", "다낭 맛집", "Da Nang things to do", "Da Nang best local food");
  }

  @Test
  void 일본_도시는_그대로_일본어로_찾는다() {
    CityCatalog.City tokyo = new CityCatalog().byCode("TYO").orElseThrow();

    assertThat(
            PlaceSearchService.queries(
                query("TYO", "미술관"), tokyo, "上野", PlaceRequestKeywords.match("미술관")))
        .extracting(PlaceSearchService.SearchQuery::text)
        .containsExactly("도쿄 미술관", "東京 上野 美術館 おすすめ", "東京 上野 観光 おすすめ スポット", "東京 上野 グルメ おすすめ");
  }

  @Test
  void 요청_낱말마다_영어가_있다() {
    assertThat(PlaceRequestKeywords.match("미술관과 라멘, 시장"))
        .extracting(PlaceRequestKeywords.Keyword::english)
        .containsExactlyInAnyOrder("art museum", "ramen", "market");
  }

  @Test
  void 현지_도시_이름은_일본은_일본어_다른_곳은_영문명이다() {
    assertThat(PlaceSearchService.cityLocal("TYO")).isEqualTo("東京");
    assertThat(PlaceSearchService.cityLocal("NGO")).isEqualTo("名古屋");
    assertThat(PlaceSearchService.cityLocal("DAD")).isEqualTo("Da Nang");
    assertThat(PlaceSearchService.cityLocal("ZZZ")).isEmpty();
  }

  private static PlaceSearchService.PlaceQuery query(String cityCode, String request) {
    return new PlaceSearchService.PlaceQuery(
        cityCode, 16.06, 108.22, request, List.of(), null, 3, null, true, false, false, null);
  }

  /** 가나 · 한자. */
  private static boolean japaneseOrKanji(int codePoint) {
    Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
    return script == Character.UnicodeScript.HIRAGANA
        || script == Character.UnicodeScript.KATAKANA
        || script == Character.UnicodeScript.HAN;
  }
}
