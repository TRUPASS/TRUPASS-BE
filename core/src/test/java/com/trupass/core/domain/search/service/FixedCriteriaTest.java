package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class FixedCriteriaTest {
  private final CityCatalog cities = new CityCatalog();
  private final SearchCriteriaResolver resolver = new SearchCriteriaResolver(cities);

  @Test
  void 저장한_조건을_다시_넣으면_같은_조건이_나온다() {
    SearchCriteria base = SearchFixtures.criteria();
    SearchCriteria criteria =
        new SearchCriteria(
            base.origin(),
            base.destination(),
            base.departureDate(),
            base.returnDate(),
            2,
            900_000L,
            8.5,
            "morning",
            LocalTime.of(6, 0),
            LocalTime.of(12, 0),
            "휴식",
            "온천",
            "조용한 여행",
            List.of("조식", "역 근처"),
            List.of());

    SearchCriteria again = again(FixedCriteria.of(criteria));

    assertThat(again).usingRecursiveComparison().ignoringFields("assumptions").isEqualTo(criteria);
  }

  @Test
  void 목표가를_넣으면_예산만_바뀐다() {
    SearchCriteria base = SearchFixtures.criteria();

    SearchCriteria again = again(FixedCriteria.within(FixedCriteria.of(base), 450_000));

    assertThat(again.budgetKrw()).isEqualTo(450_000);
    assertThat(again)
        .usingRecursiveComparison()
        .ignoringFields("assumptions", "budgetKrw")
        .isEqualTo(base);
  }

  @Test
  void 지원하는_도시는_모두_코드로_다시_찾는다() {
    for (CityCatalog.City city : cities.all()) {
      assertThat(cities.find(city.code())).as(city.nameKo()).contains(city);
    }
  }

  /** DB에 JSON으로 저장했다가 읽는 것까지 지난다. */
  private SearchCriteria again(AgentClientResDTO.Requirements fixed) {
    return resolver.resolve(
        PendingInputJson.requirements(PendingInputJson.write(fixed)), null, SearchFixtures.TODAY);
  }
}
