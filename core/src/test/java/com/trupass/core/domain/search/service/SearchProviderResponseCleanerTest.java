package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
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
import java.util.Set;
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
    given(repository.deleteExpiring(serpApi, Duration.ZERO))
        .willThrow(new DataAccessResourceFailureException("db down"));
    given(repository.deleteExpiring(places, INTERVAL)).willReturn(3);

    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(
            repository, List.of(serpApi, places), Set.of("google_places"), INTERVAL);

    assertThatCode(cleaner::purgeExpired).doesNotThrowAnyException();
    verify(repository).deleteExpiring(places, INTERVAL);
  }

  @Test
  void 미리_지우는_공급사만_정리_주기만큼_앞당기고_뜬_뒤_1분에_처음_돌아_시작_시각_기준으로_반복한다() throws Exception {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);
    Policy ignav = policy("ignav", Duration.ofHours(6));
    Policy places = policy("google_places", Duration.ofDays(30));

    new SearchProviderResponseCleaner(
            repository, List.of(ignav, places), Set.of("google_places"), Duration.ofMinutes(10))
        .purgeExpired();

    verify(repository).deleteExpiring(places, Duration.ofMinutes(10));
    verify(repository).deleteExpiring(ignav, Duration.ZERO);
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
  void 기본_설정이면_네_공급사를_지우고_Google_Places만_미리_지운다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    // Google Places 키가 비어 있어도 같다
    new SearchProviderResponseCleaner(repository, properties(Map.of())).purgeExpired();

    verify(repository).deleteExpiring(provider("google_places"), eq(INTERVAL));
    verify(repository).deleteExpiring(provider("ignav"), eq(Duration.ZERO));
    verify(repository).deleteExpiring(provider("serpapi"), eq(Duration.ZERO));
    // 추천 장소의 Google 장소 ID 캐시(30일). 장소 ID는 오래 두어도 되어 만료된 행만 지운다
    verify(repository).deleteExpiring(provider("google_place_ids"), eq(Duration.ZERO));
    verify(repository, times(4)).deleteExpiring(any(Policy.class), any(Duration.class));
  }

  @Test
  void 사진_주소_한도는_응답을_저장하지_않아_정리_대상이_아니고_장소_ID_유효기간은_설정을_따른다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    new SearchProviderResponseCleaner(
            repository, properties(Map.of("trupass.places.google-photo.id-ttl", "7d")))
        .purgeExpired();

    verify(repository)
        .deleteExpiring(
            argThat(policy ->
                policy != null
                    && policy.provider().equals("google_place_ids")
                    && policy.cacheTtl().equals(Duration.ofDays(7))),
            eq(Duration.ZERO));
    verify(repository, org.mockito.Mockito.never())
        .deleteExpiring(provider("google_place_photos"), any(Duration.class));
  }

  @Test
  void 정리_주기가_Google_Places_유효기간보다_길면_만들어지지_않는다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    // 기본 30일보다 길다
    assertThatThrownBy(() ->
            new SearchProviderResponseCleaner(
                repository,
                properties(Map.of("trupass.search.provider-cache-purge-interval", "31d"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("google_places");
    // Google Places 유효기간을 기본 주기(1시간)보다 짧게 줄여도 같다
    assertThatThrownBy(() ->
            new SearchProviderResponseCleaner(
                repository, properties(Map.of("trupass.search.google-places.cache-ttl", "30m"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("google_places");
  }

  @Test
  void 정리_주기가_다른_공급사_유효기간보다_길어도_만들어지고_그_공급사는_만료된_행만_지운다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    // Ignav 기본 6시간보다 길다
    new SearchProviderResponseCleaner(
            repository, properties(Map.of("trupass.search.provider-cache-purge-interval", "7h")))
        .purgeExpired();
    verify(repository).deleteExpiring(provider("ignav"), eq(Duration.ZERO));
    verify(repository).deleteExpiring(provider("google_places"), eq(Duration.ofHours(7)));
    // SerpApi 유효기간을 기본 주기(1시간)보다 짧게 줄여도 같다
    assertThatCode(() ->
            new SearchProviderResponseCleaner(
                repository, properties(Map.of("trupass.search.serpapi.cache-ttl", "30m"))))
        .doesNotThrowAnyException();
  }

  @Test
  void 정리_주기가_Google_Places_유효기간과_같으면_만들어진다() {
    SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);

    assertThatCode(() ->
            new SearchProviderResponseCleaner(
                repository,
                properties(Map.of("trupass.search.provider-cache-purge-interval", "30d"))))
        .doesNotThrowAnyException();
  }

  private static Policy provider(String name) {
    return argThat(policy -> policy != null && policy.provider().equals(name));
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
