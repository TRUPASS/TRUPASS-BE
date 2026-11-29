package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.enums.ConditionCategory;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchConditionBuilderTest {
  private final CityCatalog cities = new CityCatalog();

  @Test
  void 결과_화면_요청_표를_와이어프레임_순서로_만든다() {
    SearchCriteria criteria =
        SearchFixtures.criteria(1_200_000L, 8.0, LocalTime.of(6, 0), LocalTime.of(12, 0));

    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, criteria);

    assertThat(conditions)
        .extracting(
            SearchCondition::getCategory,
            SearchCondition::getLabel,
            SearchCondition::getValue,
            SearchCondition::getNote)
        .containsExactly(
            tuple(
                ConditionCategory.FLIGHT,
                "구간",
                "인천, 김포 → 오사카 (간사이, 이타미)",
                SearchConditionBuilder.MARK_NEARBY_AIRPORTS),
            tuple(ConditionCategory.FLIGHT, "출발", "12.20 (일), 오전 06:00 ~ 12:00", null),
            tuple(ConditionCategory.FLIGHT, "인원", "성인 2명", null),
            tuple(ConditionCategory.STAY, "기간", "12.20 (일) ~ 12.22 (화), 2박 3일", null),
            tuple(ConditionCategory.STAY, "예산", "항공 + 숙소 1,200,000원 이하", null),
            tuple(ConditionCategory.STAY, "리뷰", "8점 이상 (10점 만점)", null),
            tuple(
                ConditionCategory.STAY,
                "숙소 선호",
                "역 근처",
                SearchConditionBuilder.MARK_RECOMMEND_ONLY),
            tuple(
                ConditionCategory.EXPERIENCE,
                "여행 목적",
                "휴식",
                SearchConditionBuilder.MARK_RECOMMEND_ONLY));
    assertThat(conditions).extracting(SearchCondition::getSortOrder).startsWith(1, 2, 3);
    assertThat(conditions).allMatch(c -> !c.isChanged());
  }

  @Test
  void 예산이_없으면_제한_없음이고_시간대와_리뷰가_없으면_그_칸을_뺀다() {
    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, SearchFixtures.criteria());

    assertThat(conditions)
        .filteredOn(c -> c.getLabel().equals("예산"))
        .extracting(SearchCondition::getValue)
        .containsExactly(SearchConditionBuilder.NO_LIMIT);
    assertThat(conditions)
        .filteredOn(c -> c.getLabel().equals(SearchConditionBuilder.DEPARTURE_LABEL))
        .extracting(SearchCondition::getValue)
        .containsExactly("12.20 (일)");
    assertThat(conditions).extracting(SearchCondition::getLabel).doesNotContain("리뷰");
  }

  @Test
  void 기본값으로_채운_조건에는_짧은_표식이_붙는다() {
    SearchCriteria criteria =
        criteria(
            "SEL",
            "OSA",
            List.of(
                "출발지 '판교'을 찾지 못했습니다. 서울(SEL) 출발로 검색했습니다.",
                "인원을 몰라 2명으로 검색했습니다.",
                "돌아오는 날을 몰라 2박으로 검색했습니다."));

    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, criteria);

    assertThat(conditions)
        .filteredOn(c -> List.of("구간", "인원", "기간").contains(c.getLabel()))
        .extracting(SearchCondition::getLabel, SearchCondition::getNote)
        .containsExactly(
            tuple("구간", SearchConditionBuilder.MARK_ORIGIN_GUESSED),
            tuple("인원", SearchConditionBuilder.MARK_DEFAULT),
            tuple("기간", SearchConditionBuilder.MARK_DEFAULT));
  }

  @Test
  void 추가_도시를_뺐으면_구간에_표시한다() {
    SearchCriteria criteria =
        criteria("SEL", "OSA", List.of("추가 도시(교토)는 아직 함께 찾지 못해 오사카만 검색했습니다."));

    assertThat(SearchConditionBuilder.build(7L, criteria).getFirst().getNote())
        .isEqualTo(SearchConditionBuilder.MARK_CITIES_SKIPPED);
  }

  @Test
  void 공항이_하나면_공항_표식_없이_도시_이름만_쓴다() {
    SearchCriteria criteria = criteria("PUS", "FUK", List.of());

    SearchCondition route = SearchConditionBuilder.build(7L, criteria).getFirst();

    assertThat(route.getValue()).isEqualTo("김해 → 후쿠오카");
    assertThat(route.getNote()).isNull();
    assertThat(SearchConditionBuilder.route(city("SEL"), city("HKG"))).isEqualTo("인천, 김포 → 홍콩");
    assertThat(SearchConditionBuilder.route(city("PUS"), city("SIN"))).isEqualTo("김해 → 싱가포르 (창이)");
  }

  @Test
  void 앞뒤_날짜로_넓히면_출발_칸을_날짜_범위로_바꾼다() {
    SearchCriteria criteria =
        SearchFixtures.criteria(null, null, LocalTime.of(6, 0), LocalTime.of(12, 0));
    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, criteria);

    SearchConditionBuilder.widen(conditions, criteria, 3);

    assertThat(conditions)
        .filteredOn(c -> c.getLabel().equals(SearchConditionBuilder.DEPARTURE_LABEL))
        .extracting(SearchCondition::getValue, SearchCondition::getNote)
        .containsExactly(tuple("12.17 (목) ~ 12.23 (수), 오전 06:00 ~ 12:00", "앞뒤 3일로 넓힘"));
    assertThat(conditions)
        .filteredOn(c -> c.getLabel().equals("기간"))
        .extracting(SearchCondition::getValue)
        .containsExactly("12.20 (일) ~ 12.22 (화), 2박 3일");
  }

  @Test
  void 수정_요청_뒤_요청_표에서_바뀐_줄과_새_줄을_표시하고_한_줄로_요약한다() {
    List<SearchCondition> previous =
        List.of(
            row(ConditionCategory.FLIGHT, "구간", "인천, 김포 → 오사카 (간사이, 이타미)", 1),
            row(ConditionCategory.FLIGHT, "출발", "12.20 (일)", 2),
            row(ConditionCategory.STAY, "예산", "제한 없음", 3),
            row(ConditionCategory.STAY, "리뷰", "8점 이상 (10점 만점)", 4));
    List<SearchCondition> current =
        List.of(
            row(ConditionCategory.FLIGHT, "구간", "인천, 김포 → 오사카 (간사이, 이타미)", 1),
            row(ConditionCategory.FLIGHT, "출발", "12.21 (월)", 2),
            row(ConditionCategory.STAY, "예산", "항공 + 숙소 1,000,000원 이하", 3),
            row(ConditionCategory.EXPERIENCE, "여행 목적", "휴식", 4));

    String summary = SearchConditionBuilder.markChanges(previous, current);

    assertThat(current)
        .extracting(SearchCondition::getLabel, SearchCondition::isChanged)
        .containsExactly(
            tuple("구간", false), tuple("출발", true), tuple("예산", true), tuple("여행 목적", true));
    assertThat(summary)
        .isEqualTo(
            "바꾼 조건: 출발 12.20 (일) → 12.21 (월) · 예산 제한 없음 → 항공 + 숙소 1,000,000원 이하"
                + " · 여행 목적 없음 → 휴식 · 리뷰 8점 이상 (10점 만점) → 없음");
  }

  @Test
  void 바뀐_줄이_없으면_요약이_없다() {
    List<SearchCondition> current = List.of(row(ConditionCategory.FLIGHT, "인원", "성인 2명", 1));

    assertThat(
            SearchConditionBuilder.markChanges(
                List.of(row(ConditionCategory.FLIGHT, "인원", "성인 2명", 1)), current))
        .isNull();
    assertThat(current.getFirst().isChanged()).isFalse();
  }

  private static SearchCondition row(
      ConditionCategory category, String label, String value, int sortOrder) {
    return new SearchCondition(7L, category, label, value, null, false, sortOrder);
  }

  private SearchCriteria criteria(String origin, String destination, List<String> assumptions) {
    return new SearchCriteria(
        city(origin),
        city(destination),
        SearchFixtures.DEPARTURE,
        SearchFixtures.RETURN,
        2,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        List.of(),
        assumptions);
  }

  private CityCatalog.City city(String code) {
    return cities.byCode(code).orElseThrow();
  }
}
