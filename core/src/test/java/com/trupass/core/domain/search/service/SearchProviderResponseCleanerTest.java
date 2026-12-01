package com.trupass.core.domain.search.service;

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

/** 유료 공급사 응답 캐시 정리 작업. 저장소는 가짜다(실제 삭제는 SearchProviderCallRepositoryTest). */
class SearchProviderResponseCleanerTest {

  @Test
  void 한_공급사_삭제가_실패해도_예외를_던지지_않고_다음_공급사를_지운다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);
    Policy serpApi = policy("serpapi", Duration.ofHours(12));
    Policy places = policy("google_places", Duration.ofDays(30));
    given(repository.deleteExpired(serpApi))
        .willThrow(new DataAccessResourceFailureException("db down"));
    given(repository.deleteExpired(places)).willReturn(3);

    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(repository, List.of(serpApi, places));

    assertThatCode(cleaner::purgeExpired).doesNotThrowAnyException();
    verify(repository).deleteExpired(places);
  }

  private static Policy policy(String provider, Duration ttl) {
    return new Policy(
        provider, ttl, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
  }
}
