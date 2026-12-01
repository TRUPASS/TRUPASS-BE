package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.Scheduled;

/** 유료 공급사 응답 캐시 정리 작업. 저장소는 가짜다(실제 삭제는 SearchProviderCallRepositoryTest). */
class SearchProviderResponseCleanerTest {
  private static final Duration INTERVAL = Duration.ofHours(1);

  @Test
  void 한_공급사_삭제가_실패해도_예외를_던지지_않고_다음_공급사를_지운다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);
    Policy serpApi = policy("serpapi", Duration.ofHours(12));
    Policy places = policy("google_places", Duration.ofDays(30));
    given(repository.deleteExpiring(serpApi, INTERVAL))
        .willThrow(new DataAccessResourceFailureException("db down"));
    given(repository.deleteExpiring(places, INTERVAL)).willReturn(3);

    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(repository, List.of(serpApi, places), INTERVAL);

    assertThatCode(cleaner::purgeExpired).doesNotThrowAnyException();
    verify(repository).deleteExpiring(places, INTERVAL);
  }

  @Test
  void 정리_주기만큼_앞당겨_지우고_뜬_뒤_1분에_처음_돌아_시작_시각_기준으로_반복한다() throws Exception {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);
    Policy places = policy("google_places", Duration.ofDays(30));

    new SearchProviderResponseCleaner(repository, List.of(places), Duration.ofMinutes(10))
        .purgeExpired();

    verify(repository).deleteExpiring(places, Duration.ofMinutes(10));
    Scheduled scheduled =
        SearchProviderResponseCleaner.class
            .getMethod("purgeExpired")
            .getAnnotation(Scheduled.class);
    assertThat(scheduled.initialDelayString()).isEqualTo("1m");
    assertThat(scheduled.fixedRateString())
        .isEqualTo("${trupass.search.provider-cache-purge-interval:1h}");
    assertThat(scheduled.fixedDelayString()).isEmpty();
  }

  private static Policy policy(String provider, Duration ttl) {
    return new Policy(
        provider, ttl, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
  }
}
