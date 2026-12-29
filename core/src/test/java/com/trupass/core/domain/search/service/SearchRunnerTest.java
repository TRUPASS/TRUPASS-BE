package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SearchRunnerTest {

  @Test
  void 다시_하는_검색의_자리가_차면_거절하고_사용자_검색은_그대로_돈다() throws Exception {
    SearchVersionRepository versions = mock(SearchVersionRepository.class);
    SearchStepWriter writer = mock(SearchStepWriter.class);
    CountDownLatch gate = new CountDownLatch(1);
    given(versions.findById(anyLong()))
        .willAnswer(call -> {
          gate.await(10, TimeUnit.SECONDS);
          return Optional.empty();
        });
    SearchRunner runner =
        new SearchRunner(
            versions, writer, null, null, null, null, null, null, null, null, null, null);
    try {
      for (long id = 1; id <= SearchRunner.MAX_CONCURRENT_WATCHES; id++) {
        runner.onStarted(new SearchStartedEvent(id, Instant.EPOCH));
      }
      runner.onStarted(new SearchStartedEvent(100L, Instant.EPOCH));
      runner.onStarted(new SearchStartedEvent(200L, null));

      verify(writer).fail(eq(100L), eq(SearchErrorCode.SEARCH_BUSY.getCode()), anyString());
      verify(versions, timeout(5_000)).findById(200L);
      verifyNoMoreInteractions(writer);
    } finally {
      gate.countDown();
      runner.destroy();
    }
  }

  @Test
  void 실패를_적지_못한_검색은_적을_때까지_다시_적는다() {
    SearchVersionRepository versions = mock(SearchVersionRepository.class);
    SearchStepWriter writer = mock(SearchStepWriter.class);
    given(versions.findById(1L)).willThrow(new IllegalStateException("db down"));
    given(writer.fail(eq(1L), anyString(), anyString()))
        .willThrow(new IllegalStateException("db down"))
        .willThrow(new IllegalStateException("db down"))
        .willReturn(true);
    SearchRunner runner =
        new SearchRunner(
            versions, writer, null, null, null, null, null, null, null, null, null, null);
    try {
      runner.run(1L, null);
      runner.retryUnsavedFailures();
      runner.retryUnsavedFailures();
      runner.retryUnsavedFailures();
      verify(writer, times(3))
          .fail(eq(1L), eq(SearchErrorCode.SEARCH_FAILED.getCode()), anyString());
    } finally {
      runner.destroy();
    }
  }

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
