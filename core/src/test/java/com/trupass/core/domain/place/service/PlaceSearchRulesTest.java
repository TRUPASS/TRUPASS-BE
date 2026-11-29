package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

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
    assertThat(WalkTime.walkText(448)).isEqualTo("도보 8분");
    assertThat(PlaceSearchService.km(2000)).isEqualTo("2km");
    assertThat(PlaceSearchService.km(1500)).isEqualTo("1.5km");
    assertThat(PlaceSearchService.km(800)).isEqualTo("800m");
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
  void 타베로그_레딧_네이버_SNS_근거는_링크만_쓴다() {
    assertThat(PlaceSourcePolicy.usageOf("tabelog.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("s.tabelog.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("m.blog.naver.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("reddit.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("instagram.com")).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf(null)).isEqualTo("LINK_ONLY");
    assertThat(PlaceSourcePolicy.usageOf("japan-guide.com")).isEqualTo("AI_INPUT");
    // 이름에 같은 글자가 들어 있을 뿐인 다른 도메인은 막지 않는다.
    assertThat(PlaceSourcePolicy.usageOf("nottabelog.com")).isEqualTo("AI_INPUT");
  }
}
