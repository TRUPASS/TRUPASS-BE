package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.repository.SearchActivityRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

class SearchActivityLogTest {
  private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");

  private final SearchActivityRepository repository = mock(SearchActivityRepository.class);
  private final SearchActivityLog activities =
      new SearchActivityLog(repository, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void 저장하지_못해도_검색을_멈추지_않는다() {
    given(repository.insertIfInProgress(anyLong(), anyString(), any()))
        .willThrow(new QueryTimeoutException("db down"));

    assertThatCode(() -> activities.record(1L, "찾는 중입니다.")).doesNotThrowAnyException();
  }

  @Test
  void 칸보다_긴_문장은_줄여_저장한다() {
    activities.record(1L, "가".repeat(300));

    verify(repository).insertIfInProgress(1L, "가".repeat(199) + "…", NOW);
  }
}
