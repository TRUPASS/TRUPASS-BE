package com.trupass.core.domain.search.service;

import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import java.util.List;

/** 확정한 조건을 AI 해석 결과와 같은 모양으로 되돌린다. {@link SearchCriteriaResolver}에 다시 넣으면 같은 조건이 나온다. */
final class FixedCriteria {
  private FixedCriteria() {}

  static AgentClientResDTO.Requirements of(SearchCriteria criteria) {
    return with(criteria, criteria.budgetKrw());
  }

  private static AgentClientResDTO.Requirements with(SearchCriteria criteria, Long budgetKrw) {
    return new AgentClientResDTO.Requirements(
        criteria.origin().code(),
        criteria.destination().code(),
        criteria.departureDate(),
        criteria.returnDate(),
        criteria.adults(),
        budgetKrw,
        criteria.purpose(),
        criteria.coreTravelGoal(),
        criteria.desiredSatisfaction(),
        // resolver가 5점 만점을 10점 만점으로 바꾼다.
        criteria.minReviewScore() == null ? null : criteria.minReviewScore() / 2,
        criteria.accommodationPreferences(),
        List.of(),
        criteria.departurePeriod(),
        List.of());
  }

  /** 예산만 목표가로 바꾼 조건. 순위를 정할 때 목표가 안에 드는 조합을 먼저 고르게 한다. */
  static AgentClientResDTO.Requirements within(
      AgentClientResDTO.Requirements fixed, long targetKrw) {
    return new AgentClientResDTO.Requirements(
        fixed.origin(),
        fixed.destination(),
        fixed.departureDate(),
        fixed.returnDate(),
        fixed.travelers(),
        targetKrw,
        fixed.purpose(),
        fixed.coreTravelGoal(),
        fixed.desiredSatisfaction(),
        fixed.minTravelerRating(),
        fixed.accommodationPreferences(),
        fixed.transportPreferences(),
        fixed.departurePeriod(),
        fixed.additionalCities());
  }
}
