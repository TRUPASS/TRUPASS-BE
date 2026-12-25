package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationGroup;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.enums.PlaceSelectedBy;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.service.CityCatalog;
import com.trupass.core.domain.search.service.SelectedStayFinder;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.domain.search.service.StayGeocoder;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/** 저장 재시도와 잠금 순서. 저장소 · 외부 호출은 가짜로 바꾼다(흐름 전체는 PlaceRecommendationFlowTest). */
class PlaceRecommendationServiceTest {
  private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
  private static final SelectedStay STAY =
      new SelectedStay(1L, 1, 10L, "TYO", "미술관", 100L, "우에노 스테이 인", 35.7126, 139.7792, null);
  private static final PlaceMapPhotoFinder.MapPhoto MAP_PHOTO =
      new PlaceMapPhotoFinder.MapPhoto(
          "https://lh3.googleusercontent.com/place-photos/test=s480",
          "https://www.google.com/maps/place/?photo=test",
          "Test Author");

  private final SelectedStayFinder finder = mock(SelectedStayFinder.class);
  private final StayGeocoder geocoder = mock(StayGeocoder.class);
  private final PlaceSearchService search = mock(PlaceSearchService.class);
  private final PlaceRecommendationStore store = mock(PlaceRecommendationStore.class);
  private final PlaceRecommendationLock lock = mock(PlaceRecommendationLock.class);
  private final PlaceRateLimiter rateLimiter = mock(PlaceRateLimiter.class);
  private final PlaceReviewFinder reviewFinder = mock(PlaceReviewFinder.class);
  private final PlaceMapPhotoFinder mapPhotoFinder = mock(PlaceMapPhotoFinder.class);
  private final UserService userService = mock(UserService.class);
  private final PlaceRecommendationService service =
      new PlaceRecommendationService(
          finder,
          geocoder,
          search,
          store,
          lock,
          rateLimiter,
          reviewFinder,
          mapPhotoFinder,
          new CityCatalog(),
          userService,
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
    given(userService.getTravelPreference(7L))
        .willReturn(new UserResDTO.TravelPreference(30, List.of(TravelInterest.ARCHITECTURE)));
  }

  @Test
  void 회원_성향을_AI_장소_선정_입력에_싣는다() {
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(loaded());
    ArgumentCaptor<PlaceSearchService.PlaceQuery> query =
        ArgumentCaptor.forClass(PlaceSearchService.PlaceQuery.class);

    service.recommend(7L, 1L, 1, null);

    verify(search).find(query.capture());
    assertThat(query.getValue().travelerProfile())
        .isEqualTo(new PlaceClientReqDTO.TravelerProfile(30, List.of("건축 · 도시 산책")));
  }

  @Test
  void 회원_성향을_읽지_못해도_성향_없이_장소를_고른다() {
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(loaded());
    given(userService.getTravelPreference(7L))
        .willThrow(new GeneralException(UserErrorCode.WITHDRAWN_USER));
    ArgumentCaptor<PlaceSearchService.PlaceQuery> query =
        ArgumentCaptor.forClass(PlaceSearchService.PlaceQuery.class);

    assertThat(service.recommend(7L, 1L, 1, null).recommendationNo()).isEqualTo(2);

    verify(search).find(query.capture());
    assertThat(query.getValue().travelerProfile()).isNull();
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
  void 좌표가_있는_숙소는_위치를_찾지_않는다() {
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(loaded());

    service.recommend(7L, 1L, 1, null);

    verify(geocoder, never()).fill(any(SelectedStay.class));
  }

  @Test
  void 좌표가_없는_숙소는_이름으로_위치를_찾아_추천한다() {
    SelectedStay noLocation =
        new SelectedStay(1L, 1, 10L, "TYO", "미술관", 100L, "우에노 스테이 인", null, null, null);
    given(finder.find(7L, 1L, 1)).willReturn(noLocation);
    given(geocoder.fill(noLocation)).willReturn(STAY);
    given(store.save(eq(noLocation), any(), any(), any(), any()))
        .willReturn(loaded(NOW.plus(Duration.ofDays(1)), null, null));

    PlaceResDTO.Recommendation response = service.recommend(7L, 1L, 1, null);

    assertThat(response.recommendationNo()).isEqualTo(2);
    verify(geocoder).fill(noLocation);
    // 찾은 좌표로 장소를 찾지만 스냅샷에는 적지 않는다(Google 약관: 좌표는 30일 캐시에만)
    ArgumentCaptor<PlaceSearchService.PlaceQuery> query =
        ArgumentCaptor.forClass(PlaceSearchService.PlaceQuery.class);
    verify(search).find(query.capture());
    assertThat(query.getValue().latitude()).isEqualTo(35.7126);
    verify(store).save(eq(noLocation), any(), any(), any(), any());
    // 이번 응답에는 찾은 좌표를 준다
    assertThat(response.hotel().latitude()).isEqualTo(35.7126);
    assertThat(response.hotel().longitude()).isEqualTo(139.7792);
    verify(geocoder, never()).locate(any(), any(), any());
  }

  @Test
  void 공급사가_준_좌표는_스냅샷에_그대로_적는다() {
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(loaded());

    PlaceResDTO.Recommendation response = service.recommend(7L, 1L, 1, null);

    verify(store).save(eq(STAY), any(), any(), any(), any());
    assertThat(response.hotel().latitude()).isEqualTo(35.7126);
  }

  @Test
  void 저장한_숙소_좌표가_없으면_응답할_때_위치_검색_캐시에서_채운다() {
    given(store.latest(10L))
        .willReturn(Optional.of(loaded(NOW.plus(Duration.ofDays(1)), null, null)));
    given(geocoder.locate(100L, "우에노 스테이 인", "TYO"))
        .willReturn(Optional.of(new SearchClientResDTO.StayLocation(35.7127, 139.7793)));

    PlaceResDTO.Recommendation response = service.latest(7L, 1L, 1);

    assertThat(response.hotel().latitude()).isEqualTo(35.7127);
    assertThat(response.hotel().longitude()).isEqualTo(139.7793);
  }

  @Test
  void 캐시에서도_못_채우면_숙소_좌표는_null이다() {
    given(store.latest(10L))
        .willReturn(Optional.of(loaded(NOW.plus(Duration.ofDays(1)), null, null)));
    given(geocoder.locate(any(), any(), any())).willReturn(Optional.empty());

    PlaceResDTO.Recommendation response = service.latest(7L, 1L, 1);

    assertThat(response.hotel().latitude()).isNull();
    assertThat(response.hotel().longitude()).isNull();
  }

  @Test
  void 저장한_숙소_좌표가_있으면_위치를_찾지_않는다() {
    given(store.latest(10L)).willReturn(Optional.of(loaded()));

    assertThat(service.latest(7L, 1L, 1).hotel().latitude()).isEqualTo(35.7126);
    verify(geocoder, never()).locate(any(), any(), any());
  }

  @Test
  void 위치를_찾지_못하면_횟수를_세지_않고_PLACE422_2다() {
    SelectedStay noLocation =
        new SelectedStay(1L, 1, 10L, "TYO", "미술관", 100L, "우에노 스테이 인", null, null, null);
    given(finder.find(7L, 1L, 1)).willReturn(noLocation);
    given(geocoder.fill(noLocation)).willReturn(noLocation);

    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.STAY_LOCATION_MISSING));
    verify(rateLimiter, never()).acquire(anyLong());
    verify(search, never()).find(any());
    verify(lock).unlock(held);
  }

  @Test
  void 지원하지_않는_도시나_이미_만들고_있는_버전이면_유료_위치_찾기를_부르지_않는다() {
    SelectedStay noLocation =
        new SelectedStay(1L, 1, 10L, "TYO", "미술관", 100L, "우에노 스테이 인", null, null, null);
    given(finder.find(7L, 1L, 1)).willReturn(noLocation);
    org.mockito.BDDMockito.willThrow(new GeneralException(PlaceErrorCode.PLACES_NOT_LOADED))
        .willDoNothing()
        .given(search)
        .checkCity("TYO");
    given(lock.tryLock(10L)).willReturn(Optional.empty());

    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PLACES_NOT_LOADED));
    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.RECOMMENDATION_CONFLICT));
    verify(geocoder, never()).fill(any(SelectedStay.class));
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
  void 후기_검색에_실패한_장소가_있으면_10분_뒤_없으면_하루_뒤에_다시_찾는다() {
    given(search.find(any())).willReturn(result(2));
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(loaded());
    service.recommend(7L, 1L, 1, null);

    given(search.find(any())).willReturn(result(0));
    service.recommend(7L, 1L, 1, null);

    ArgumentCaptor<PlaceSearchService.Result> results =
        ArgumentCaptor.forClass(PlaceSearchService.Result.class);
    ArgumentCaptor<Instant> expireAt = ArgumentCaptor.forClass(Instant.class);
    verify(store, times(2)).save(eq(STAY), any(), results.capture(), eq(NOW), expireAt.capture());
    assertThat(results.getAllValues())
        .extracting(PlaceSearchService.Result::reviewFailures)
        .containsExactly(2, 0);
    assertThat(expireAt.getAllValues())
        .containsExactly(NOW.plus(Duration.ofMinutes(10)), NOW.plus(Duration.ofHours(24)));
  }

  @Test
  void 후기를_다시_찾을_차례를_못_잡으면_다시_찾지_않고_저장된_후기를_돌려준다() {
    given(store.latest(10L)).willReturn(Optional.of(expiredLoaded()));
    given(store.claimReviewRefresh(eq(99L), eq(NOW), any())).willReturn(false);

    assertThat(service.latest(7L, 1L, 1).recommendationNo()).isEqualTo(2);
    verify(reviewFinder, never()).find(any(), org.mockito.ArgumentMatchers.anyBoolean());
    verify(store, never())
        .replaceReviews(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
  }

  @Test
  void 후기를_다시_찾을_차례를_잡으면_다시_찾고_실패_수와_다시_찾을_시각을_남긴다() {
    given(store.latest(10L)).willReturn(Optional.of(expiredLoaded()));
    given(store.claimReviewRefresh(99L, NOW, NOW.plus(Duration.ofMinutes(2)))).willReturn(true);
    given(reviewFinder.<Long>find(any(), eq(true)))
        .willReturn(new PlaceReviewFinder.Found<>(Map.of(), 1, Map.of()));
    given(
            store.replaceReviews(
                any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any()))
        .willReturn(Map.of());

    PlaceResDTO.Recommendation response = service.latest(7L, 1L, 1);

    verify(store).replaceReviews(99L, Map.of(), Map.of(), 1, NOW, NOW.plus(Duration.ofMinutes(10)));
    assertThat(response.notices()).containsExactly("후기 검색에 실패한 장소가 1곳 있습니다.");
  }

  @Test
  void 새_추천은_잠금을_푼_뒤에_Google_Maps_사진을_찾아_응답에만_채운다() {
    PlaceRecommendationStore.Loaded saved = loadedWithItem();
    given(store.save(eq(STAY), any(), any(), any(), any())).willReturn(saved);
    given(mapPhotoFinder.find(saved)).willReturn(Map.of(5L, MAP_PHOTO));

    PlaceResDTO.Recommendation response = service.recommend(7L, 1L, 1, null);

    // 사진 조회(외부 호출, 최대 3초)가 같은 버전의 다른 요청을 막지 않게 잠금을 먼저 푼다
    InOrder order = inOrder(store, lock, mapPhotoFinder);
    order.verify(store).save(eq(STAY), any(), any(), any(), any());
    order.verify(lock).unlock(held);
    order.verify(mapPhotoFinder).find(saved);
    PlaceResDTO.RecommendedPlace place = response.groups().getFirst().places().getFirst();
    assertThat(place.photoUrl()).isEqualTo(MAP_PHOTO.photoUrl());
    assertThat(place.photoThumbnailUrl()).isNull();
    assertThat(place.photoPageUrl()).isEqualTo(MAP_PHOTO.pageUrl());
    assertThat(place.photoSource()).isEqualTo("GOOGLE_MAPS");
    assertThat(place.photoAuthor()).isEqualTo("Test Author");
    // 저장한 항목에는 쓰지 않는다
    assertThat(saved.items().getFirst().getPhotoUrl()).isNull();
    assertThat(saved.items().getFirst().getPhotoPageUrl()).isNull();
  }

  @Test
  void 추천_저장에_실패하면_사진을_찾지_않는다() {
    given(store.save(eq(STAY), any(), any(), any(), any()))
        .willThrow(collision())
        .willThrow(collision());

    assertThatThrownBy(() -> service.recommend(7L, 1L, 1, null))
        .isInstanceOf(GeneralException.class);

    verify(mapPhotoFinder, never()).find(any());
  }

  @Test
  void 저장한_추천을_볼_때도_Google_Maps_사진을_찾아_응답에만_채운다() {
    PlaceRecommendationStore.Loaded saved = loadedWithItem();
    given(store.latest(10L)).willReturn(Optional.of(saved));
    given(mapPhotoFinder.find(saved)).willReturn(Map.of(5L, MAP_PHOTO));

    PlaceResDTO.Recommendation response = service.latest(7L, 1L, 1);

    PlaceResDTO.RecommendedPlace place = response.groups().getFirst().places().getFirst();
    assertThat(place.photoUrl()).isEqualTo(MAP_PHOTO.photoUrl());
    assertThat(place.photoSource()).isEqualTo("GOOGLE_MAPS");
    assertThat(place.photoAuthor()).isEqualTo("Test Author");
    assertThat(saved.items().getFirst().getPhotoUrl()).isNull();
    verify(mapPhotoFinder, times(1)).find(saved);
  }

  @Test
  void 사진을_못_찾으면_사진_없이_그대로_응답한다() {
    PlaceRecommendationStore.Loaded saved = loadedWithItem();
    given(store.latest(10L)).willReturn(Optional.of(saved));
    given(mapPhotoFinder.find(saved)).willReturn(Map.of());

    PlaceResDTO.RecommendedPlace place =
        service.latest(7L, 1L, 1).groups().getFirst().places().getFirst();

    assertThat(place.photoUrl()).isNull();
    assertThat(place.photoSource()).isNull();
    assertThat(place.photoAuthor()).isNull();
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
    return result(0);
  }

  private static PlaceSearchService.Result result(int reviewFailures) {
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
        reviewFailures,
        "2026-11-18.0",
        null);
  }

  /** 후기를 다시 찾을 시각이 지난 추천(id 99). */
  private static PlaceRecommendationStore.Loaded expiredLoaded() {
    PlaceRecommendation recommendation = recommendation(NOW.minus(Duration.ofMinutes(1)));
    org.springframework.test.util.ReflectionTestUtils.setField(recommendation, "id", 99L);
    return new PlaceRecommendationStore.Loaded(
        recommendation, List.of(), List.of(), List.of(), Map.of());
  }

  private static PlaceRecommendationStore.Loaded loaded() {
    return loaded(NOW.plus(Duration.ofDays(1)), 35.7126, 139.7792);
  }

  /** 사진이 없는 장소 하나(항목 id 5)가 든 추천. */
  private static PlaceRecommendationStore.Loaded loadedWithItem() {
    PlaceRecommendationItem item =
        new PlaceRecommendationItem(
            99L,
            "sight",
            1,
            1L,
            "r-1",
            "国立西洋美術館",
            "국립서양미술관",
            null,
            "미술관",
            "이유",
            null,
            "art_museum",
            35.7154,
            139.7758,
            437,
            null,
            null,
            List.of());
    org.springframework.test.util.ReflectionTestUtils.setField(item, "id", 5L);
    return new PlaceRecommendationStore.Loaded(
        recommendation(NOW.plus(Duration.ofDays(1))),
        List.of(new PlaceRecommendationGroup(99L, "sight", 1, "볼거리", null, 1_000)),
        List.of(item),
        List.of(),
        Map.of());
  }

  private static PlaceRecommendationStore.Loaded loaded(
      Instant reviewsExpireAt, Double latitude, Double longitude) {
    return new PlaceRecommendationStore.Loaded(
        recommendation(reviewsExpireAt, latitude, longitude),
        List.of(),
        List.of(),
        List.of(),
        Map.of());
  }

  private static PlaceRecommendation recommendation(Instant reviewsExpireAt) {
    return recommendation(reviewsExpireAt, 35.7126, 139.7792);
  }

  private static PlaceRecommendation recommendation(
      Instant reviewsExpireAt, Double latitude, Double longitude) {
    return new PlaceRecommendation(
        10L,
        2,
        100L,
        "우에노 스테이 인",
        null,
        latitude,
        longitude,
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
        reviewsExpireAt);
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
            Duration.ofHours(48),
            null,
            null,
            null,
            null,
            null,
            null,
            null),
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }
}
