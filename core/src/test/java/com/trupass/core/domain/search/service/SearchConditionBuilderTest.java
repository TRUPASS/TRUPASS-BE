package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.enums.ConditionCategory;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchConditionBuilderTest {

  @Test
  void 결과_화면_요청_표를_순서대로_만든다() {
    SearchCriteria criteria =
        SearchFixtures.criteria(1_200_000L, 8.0, LocalTime.of(6, 0), LocalTime.of(12, 0));

    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, criteria);

    assertThat(conditions)
        .extracting(
            SearchCondition::getCategory, SearchCondition::getLabel, SearchCondition::getValue)
        .containsExactly(
            tuple(ConditionCategory.FLIGHT, "출발지", "서울(SEL)"),
            tuple(ConditionCategory.FLIGHT, "도착지", "오사카(OSA)"),
            tuple(ConditionCategory.FLIGHT, "가는 날", "2026.12.20 (일)"),
            tuple(ConditionCategory.FLIGHT, "오는 날", "2026.12.22 (화)"),
            tuple(ConditionCategory.FLIGHT, "출발 시간대", "오전 06:00–12:00"),
            tuple(ConditionCategory.FLIGHT, "인원", "성인 2명"),
            tuple(ConditionCategory.FLIGHT, "예산", "1,200,000원"),
            tuple(ConditionCategory.STAY, "숙박", "2박"),
            tuple(ConditionCategory.STAY, "리뷰 점수", "8점 이상(10점 만점)"),
            tuple(ConditionCategory.STAY, "숙소 선호", "역 근처"),
            tuple(ConditionCategory.EXPERIENCE, "여행 목적", "휴식"));
    assertThat(conditions).extracting(SearchCondition::getSortOrder).startsWith(1, 2, 3);
    assertThat(conditions).allMatch(c -> !c.isChanged());
  }

  @Test
  void 예산과_시간대가_없으면_제한_없음이다() {
    List<SearchCondition> conditions = SearchConditionBuilder.build(7L, SearchFixtures.criteria());

    assertThat(conditions)
        .filteredOn(c -> List.of("예산", "출발 시간대", "리뷰 점수").contains(c.getLabel()))
        .extracting(SearchCondition::getValue)
        .containsOnly(SearchConditionBuilder.NO_LIMIT);
  }
}
