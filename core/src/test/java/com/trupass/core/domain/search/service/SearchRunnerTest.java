package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchRunnerTest {

  @Test
  void 수정_요청이_없으면_항공_문장을_그대로_보낸다() {
    assertThat(SearchRunner.planPrompt("12월 20일 오사카 2명", List.of())).isEqualTo("12월 20일 오사카 2명");
  }

  @Test
  void 수정_요청은_번호를_붙여_항공_문장_뒤에_붙이고_최근_4개만_남긴다() {
    String prompt =
        SearchRunner.planPrompt("12월 20일 오사카 2명", List.of("첫째", "둘째", "셋째", "넷째", "하루 늦게 출발"));

    assertThat(prompt)
        .isEqualTo(
            """
            12월 20일 오사카 2명

            수정 요청(뒤의 요청이 앞 요청과 위 문장보다 우선한다):
            1. 둘째
            2. 셋째
            3. 넷째
            4. 하루 늦게 출발\
            """);
  }

  @Test
  void 숙소_조건_여행_목적_관심사_중_하나라도_있으면_취향이_있다() {
    assertThat(SearchRunner.hasTaste(criteria(null, List.of()), null)).isFalse();
    assertThat(SearchRunner.hasTaste(criteria(" ", List.of()), preference(List.of()))).isFalse();
    // 연령대만으로는 취향을 알 수 없다
    assertThat(SearchRunner.hasTaste(criteria(null, List.of()), preference(null))).isFalse();

    assertThat(SearchRunner.hasTaste(criteria("휴식", List.of()), null)).isTrue();
    assertThat(SearchRunner.hasTaste(criteria(null, List.of("조식")), null)).isTrue();
    assertThat(
            SearchRunner.hasTaste(
                criteria(null, List.of()), preference(List.of(TravelInterest.RELAXATION))))
        .isTrue();
  }

  private static UserResDTO.TravelPreference preference(List<TravelInterest> interests) {
    return new UserResDTO.TravelPreference(30, interests);
  }

  private static SearchCriteria criteria(String purpose, List<String> accommodationPreferences) {
    SearchCriteria base = SearchFixtures.criteria();
    return new SearchCriteria(
        base.origin(),
        base.destination(),
        base.departureDate(),
        base.returnDate(),
        base.adults(),
        null,
        null,
        null,
        null,
        null,
        purpose,
        null,
        null,
        accommodationPreferences,
        List.of());
  }
}
