package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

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
}
