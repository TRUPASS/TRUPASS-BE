package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.enums.PlaceSelectedBy;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.service.CityCatalog;
import com.trupass.core.domain.search.service.SelectedStayFinder;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/** 저장 재시도와 잠금 순서. 저장소 · 외부 호출은 가짜로 바꾼다(흐름 전체는 PlaceRecommendationFlowTest). */
class PlaceRecommendationServiceTest {
  private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
  private static final SelectedStay STAY =
      new SelectedStay(1L, 1, 10L, "TYO", "미술관", 100L, "우에노 스테이 인", 35.7126, 139.7792, null);

  private final SelectedStayFinder finder = mock(SelectedStayFinder.class);
  private final PlaceSearchService search = mock(PlaceSearchService.class);
  private final PlaceRecommendationStore store = mock(PlaceRecommendationStore.class);
  private final PlaceRecommendationLock lock = mock(PlaceRecommendationLock.class);
  private final PlaceRateLimiter rateLimiter = mock(PlaceRateLimiter.class);
  private final PlaceReviewFinder reviewFinder = mock(PlaceReviewFinder.class);
  private final PlaceRecommendationService service =
      new PlaceRecommendationService(
          finder,
          search,
          store,
          lock,
          rateLimiter,
          reviewFinder,
          new CityCatalog(),
          Clock.fixed(NOW, ZoneOffset.UTC),
          properties());
  private final PlaceRecommendationLock.Held held =
      new PlaceRecommendationLock.Held("place:busy:10", "token");

  @BeforeEach
  void setUp() {
    given(finder.find(7L, 1L, 1)).willReturn(STAY);
    given(lock.tryLock(10L)).willReturn(Optional.of(held));
    given(store.revisions(10L)).willReturn(List.of());
    given(search.find(any())).willReturn(result());
  }

  @Test
  void 추천_번호가_한_번_겹치면_다시_저장한다() {
    given(store.save(eq(STAY), any(), any(), any(), any()))
        .willThrow(collision())
        .willReturn(loaded());

    assertThat(service.recommend(7L, 1L, 1, null).recommendationNo()).isEqualTo(2);
    verify(store, times(2)).save(eq(STAY), any(), any(), any(), any());
    verify(lock).unlock(held);
  }

  @Test
  void 두_번_겹치면_PLACE409_1이고_다른_무결성_오류는_그대로_던진다() {
    given(store.save(eq(STAY), any(), any(), any(), any()))
        .willThrow(collision())
        .willThrow(collision());
    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.RECOMMENDATION_CONFLICT));

    DataIntegrityViolationException tooLong =
        new DataIntegrityViolationException(
            "value too long",
            new ConstraintViolationException(
                "value too long", new SQLException("value too long", "22001"), null));
    given(store.save(eq(STAY), any(), any(), any(), any())).willThrow(tooLong);
    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null)).isSameAs(tooLong);
    // 실패해도 잠금은 푼다
    verify(lock, times(2)).unlock(held);
  }

  @Test
  void 같은_버전을_만들고_있으면_횟수를_세지_않고_PLACE409_1이다() {
    given(lock.tryLock(10L)).willReturn(Optional.empty());

    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.RECOMMENDATION_CONFLICT));
    verify(rateLimiter, never()).acquire(anyLong());
    verify(search, never()).find(any());
  }

  @Test
  void 장소_데이터가_없는_도시는_잠그기_전에_거절한다() {
    org.mockito.BDDMockito.willThrow(new GeneralException(PlaceErrorCode.PLACES_NOT_LOADED))
        .given(search)
        .checkCity("TYO");

    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PLACES_NOT_LOADED));
    verify(lock, never()).tryLock(anyLong());
    verify(rateLimiter, never()).acquire(anyLong());
  }

  @Test
  void 번호_충돌은_제약_이름으로_가린다() {
    assertThat(PlaceRecommendationStore.isNumberCollision(collision())).isTrue();
    // JDBC 번역기가 붙어 DuplicateKeyException으로 와도 SQLState와 메시지로 가린다
    assertThat(
            PlaceRecommendationStore.isNumberCollision(
                new DuplicateKeyException(
                    "dup",
                    new SQLException(
                        "duplicate key value violates unique constraint"
                            + " \"uk_place_recommendations_no\"",
                        "23505"))))
        .isTrue();
    assertThat(
            PlaceRecommendationStore.isNumberCollision(
                new DataIntegrityViolationException(
                    "other unique",
                    new ConstraintViolationException(
                        "dup",
                        new SQLException("dup", "23505"),
                        "uk_place_recommendation_items_no"))))
        .isFalse();
    assertThat(PlaceRecommendationStore.isNumberCollision(new IllegalStateException())).isFalse();
  }

  private static DataIntegrityViolationException collision() {
    return new DataIntegrityViolationException(
        "could not execute statement",
        new ConstraintViolationException(
            "could not execute statement",
            new SQLException("duplicate key", "23505"),
            "uk_place_recommendations_no"));
  }

  private static PlaceSearchService.Result result() {
    return new PlaceSearchService.Result(
        "mock",
        List.of("mock"),
        "TYO",
        "上野",
        null,
        "미술관",
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        PlaceSelectedBy.RULE,
        null,
        null,
        List.of(),
        0,
        "2026-11-18.0",
        null);
  }

  private static PlaceRecommendationStore.Loaded loaded() {
    PlaceRecommendation recommendation =
        new PlaceRecommendation(
            10L,
            2,
            100L,
            "우에노 스테이 인",
            null,
            35.7126,
            139.7792,
            "TYO",
            "上野",
            null,
            "미술관",
            null,
            List.of(),
            List.of(),
            PlaceSelectedBy.RULE,
            "mock",
            List.of(),
            "2026-11-18.0",
            null,
            null,
            NOW,
            NOW,
            0,
            NOW.plus(Duration.ofDays(1)));
    return new PlaceRecommendationStore.Loaded(
        recommendation, List.of(), List.of(), List.of(), Map.of());
  }

  private static TrupassProperties properties() {
    return new TrupassProperties(
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        new TrupassProperties.Places(
            Duration.ofSeconds(8),
            Duration.ofSeconds(20),
            30,
            Duration.ofHours(24),
            null,
            null,
            null,
            null,
            null),
        null);
  }
}
