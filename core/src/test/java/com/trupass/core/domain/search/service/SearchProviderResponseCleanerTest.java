package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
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

  @Test
  void 기본_설정이면_정리_주기_1시간이_모든_공급사_유효기간보다_짧아_만들어지고_세_공급사를_지운다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    new SearchProviderResponseCleaner(repository, properties(Map.of())).purgeExpired();

    verify(repository, times(3)).deleteExpiring(any(Policy.class), eq(INTERVAL));
  }

  @Test
  void 정리_주기가_가장_짧은_공급사_유효기간보다_길면_만들어지지_않는다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    // Ignav 기본 6시간보다 길다
    assertThatThrownBy(() ->
            new SearchProviderResponseCleaner(
                repository,
                properties(Map.of("trupass.search.provider-cache-purge-interval", "7h"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ignav");
    // 공급사 유효기간을 기본 주기(1시간)보다 짧게 줄여도 같다
    assertThatThrownBy(() ->
            new SearchProviderResponseCleaner(
                repository, properties(Map.of("trupass.search.serpapi.cache-ttl", "30m"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("serpapi");
  }

  @Test
  void 정리_주기가_가장_짧은_공급사_유효기간과_같으면_만들어진다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    assertThatCode(() ->
            new SearchProviderResponseCleaner(
                repository,
                properties(Map.of("trupass.search.provider-cache-purge-interval", "6h"))))
        .doesNotThrowAnyException();
  }

  /** 설정 값이 실제로 묶이는 방식대로 만든다. 값을 안 주면 application.yml이 아니라 레코드 기본값이다. */
  private static TrupassProperties properties(Map<String, String> values) {
    return new Binder(new MapConfigurationPropertySource(values))
        .bindOrCreate("trupass", TrupassProperties.class);
  }

  private static Policy policy(String provider, Duration ttl) {
    return new Policy(
        provider, ttl, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
  }
}
