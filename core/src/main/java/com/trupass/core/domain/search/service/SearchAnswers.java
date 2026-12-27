package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.service.CityCatalog.City;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO.Requirements;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 되묻기에 받은 답을 해석해 둔 조건과 합친다. 답한 값만 바꾸고 나머지 조건(예산, 숙소 선호 등)은 그대로 둔다. */
final class SearchAnswers {
  private SearchAnswers() {}

  /**
   * @param city 답한 목적지. 답하지 않았으면 null.
   */
  static Requirements merge(Requirements base, @Nullable City city, SearchReqDTO.Answer answer) {
    // 출발일을 새로 받으면 앞에서 해석한 돌아오는 날은 맞지 않을 수 있어 버린다.
    LocalDate returnDate =
        answer.departureDate() != null || answer.returnDate() != null
            ? answer.returnDate()
            : base.returnDate();
    return new Requirements(
        base.origin(),
        city == null ? base.destination() : city.nameKo(),
        answer.departureDate() == null ? base.departureDate() : answer.departureDate(),
        returnDate,
        answer.travelers() == null ? base.travelers() : answer.travelers(),
        base.budgetKrw(),
        base.purpose(),
        base.coreTravelGoal(),
        base.desiredSatisfaction(),
        base.minTravelerRating(),
        base.accommodationPreferences(),
        base.transportPreferences(),
        base.departurePeriod(),
        base.additionalCities());
  }

  /** 답한 값만 적은 글. 다음 수정 요청에서 AI가 문장과 함께 읽는다. */
  static String text(@Nullable City city, SearchReqDTO.Answer answer) {
    List<String> parts = new ArrayList<>();
    if (city != null) {
      parts.add("목적지 " + city.nameKo());
    }
    if (answer.departureDate() != null) {
      parts.add("출발일 " + answer.departureDate());
    }
    if (answer.returnDate() != null) {
      parts.add("돌아오는 날 " + answer.returnDate());
    }
    if (answer.travelers() != null) {
      parts.add("인원 " + answer.travelers() + "명");
    }
    return String.join(", ", parts);
  }
}
