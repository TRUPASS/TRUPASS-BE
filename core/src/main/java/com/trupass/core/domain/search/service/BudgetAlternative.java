package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import com.trupass.core.domain.search.service.CandidateSelector.FlightCandidate;
import com.trupass.core.domain.search.service.CandidateSelector.StayCandidate;
import com.trupass.core.domain.search.service.ResultRanker.StayDates;

/** 날짜를 바꿔 찾은, 예산에 맞는 항공 + 숙소 한 쌍. 후보 key는 바꾼 날짜 안에서만 유일하다. */
record BudgetAlternative(
    AlternativeKind kind, FlightCandidate flight, StayCandidate stay, StayDates dates) {

  long totalKrw() {
    return Math.addExact(flight.priceKrw().amount(), stay.priceKrw().amount());
  }
}
