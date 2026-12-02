package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.place.service.PlaceMapPhotoFinder.MapPhoto;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 사진 없는 장소의 지도 서비스 사진 찾기. 공급사 호출은 가짜로 바꾼다. 장소는 합성 데이터다. */
class PlaceMapPhotoFinderTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final String PAGE_URL = "https://www.google.com/maps/place/?photo=test";

  private final PlaceMapPhotoClient client = mock(PlaceMapPhotoClient.class);
  private final MutableClock clock = new MutableClock(NOW);

  @BeforeEach
  void setUp() {
    given(client.enabled()).willReturn(true);
    // 기본: 이름이 곧 장소 ID이고, 장소마다 사진이 하나 있다
    willAnswer(inv -> Optional.of("id-" + inv.<String>getArgument(0)))
        .given(client)
        .placeId(anyString(), anyDouble(), anyDouble());
    willAnswer(inv ->
            Optional.of(
                new PlaceClientResDTO.MapPhotoRef(
                    photoName(inv.getArgument(0)), PAGE_URL, "Test Author")))
        .given(client)
        .firstPhoto(anyString());
    willAnswer(inv -> Optional.of(photoUri(inv.getArgument(0))))
        .given(client)
        .photoUri(anyString(), anyInt());
  }

  // ---- 찾을 장소 고르기 ----

  @Test
  void 사진도_후기_썸네일도_없는_장소만_찾는다() {
    PlaceRecommendationItem photo = item(1L, "p1");
    photo.changePhoto("https://img.example/a.jpg", null, "https://blog.example/a");
    PlaceRecommendationItem thumbnailOnly = item(2L, "p2");
    thumbnailOnly.changePhoto(null, "https://search1.kakaocdn.net/b", null);
    PlaceRecommendationItem reviewThumbnail = item(3L, "p3");
    PlaceRecommendationItem reviewWithoutThumbnail = item(4L, "p4");
    PlaceRecommendationItem none = item(5L, "p5");
    PlaceRecommendationStore.Loaded loaded =
        loaded(
            List.of(photo, thumbnailOnly, reviewThumbnail, reviewWithoutThumbnail, none),
            Map.of(
                3L,
                List.of(review(3L, null), review(3L, "https://img.example/review.jpg")),
                4L,
                List.of(review(4L, null))));

    Map<Long, MapPhoto> found = finder().find(loaded);

    assertThat(found).containsOnlyKeys(4L, 5L);
    assertThat(found.get(5L))
        .isEqualTo(new MapPhoto(photoUri(photoName("id-p5")), PAGE_URL, "Test Author"));
    verify(client, times(2)).placeId(anyString(), anyDouble(), anyDouble());
    verify(client).placeId("p4", 35.7154, 139.7758);
    verify(client).placeId("p5", 35.7154, 139.7758);
    verify(client).photoUri(photoName("id-p5"), 480);
    // 저장한 항목은 바꾸지 않는다
    assertThat(none.getPhotoUrl()).isNull();
    assertThat(none.getPhotoThumbnailUrl()).isNull();
    assertThat(none.getPhotoPageUrl()).isNull();
  }

  @Test
  void 이름이나_좌표가_없는_장소는_찾지_않는다() {
    PlaceRecommendationItem blank = item(1L, " ");
    PlaceRecommendationItem zero = item(2L, "p2", 0, 0);
    PlaceRecommendationItem nan = item(3L, "p3", Double.NaN, 139.7758);
    PlaceRecommendationItem unsaved = item(null, "p4");

    assertThat(finder().find(loaded(List.of(blank, zero, nan, unsaved), Map.of()))).isEmpty();

    verify(client, never()).placeId(anyString(), anyDouble(), anyDouble());
  }

  @Test
  void 한_응답에_화면_순서로_10곳까지만_찾는다() {
    List<PlaceRecommendationItem> items = new ArrayList<>();
    for (long id = 1; id <= 13; id++) {
      items.add(item(id, "p" + id));
    }
    // 이미 사진이 있는 장소는 10곳에 세지 않는다
    items.get(1).changePhoto("https://img.example/a.jpg", null, null);

    Map<Long, MapPhoto> found = finder().find(loaded(items, Map.of()));

    assertThat(found).containsOnlyKeys(1L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L);
    verify(client, times(PlaceMapPhotoFinder.MAX_PLACES)).photoUri(anyString(), anyInt());
    verify(client, never()).placeId(eq("p12"), anyDouble(), anyDouble());
  }

  // ---- 유료 호출 아끼기 ----

  @Test
  void 장소를_못_찾았거나_사진이_없으면_유료_호출을_하지_않는다() {
    given(client.placeId(eq("p1"), anyDouble(), anyDouble())).willReturn(Optional.empty());
    given(client.firstPhoto("id-p2")).willReturn(Optional.empty());

    Map<Long, MapPhoto> found =
        finder().find(loaded(List.of(item(1L, "p1"), item(2L, "p2"), item(3L, "p3")), Map.of()));

    assertThat(found).containsOnlyKeys(3L);
    verify(client, never()).firstPhoto("id-p1");
    verify(client, times(1)).photoUri(anyString(), anyInt());
    verify(client).photoUri(photoName("id-p3"), 480);
  }

  @Test
  void 한도가_찼으면_사진_없이_주고_1분_동안_다시_부르지_않는다() {
    // 한도가 찼으면 감싸개가 유료 호출 없이 던진다(PaidPlaceMapPhotoClientTest)
    given(client.photoUri(anyString(), anyInt()))
        .willThrow(new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED));
    PlaceMapPhotoFinder finder = finder();
    PlaceRecommendationStore.Loaded loaded = loaded(List.of(item(1L, "p1")), Map.of());

    assertThat(finder.find(loaded)).isEmpty();
    clock.advance(Duration.ofSeconds(59));
    assertThat(finder.find(loaded)).isEmpty();
    verify(client, times(1)).photoUri(anyString(), anyInt());

    clock.advance(Duration.ofSeconds(2));
    assertThat(finder.find(loaded)).isEmpty();
    verify(client, times(2)).photoUri(anyString(), anyInt());
  }

  @Test
  void 장소_ID_찾기가_실패해도_1분만_기억한다() {
    given(client.placeId(anyString(), anyDouble(), anyDouble()))
        .willThrow(new GeneralException(PlaceErrorCode.SEARCH_TIMEOUT))
        .willReturn(Optional.of("id-p1"));
    PlaceMapPhotoFinder finder = finder();
    PlaceRecommendationStore.Loaded loaded = loaded(List.of(item(1L, "p1")), Map.of());

    assertThat(finder.find(loaded)).isEmpty();
    assertThat(finder.find(loaded)).isEmpty();
    verify(client, times(1)).placeId(anyString(), anyDouble(), anyDouble());

    clock.advance(PlaceMapPhotoFinder.FAILURE_TTL);
    assertThat(finder.find(loaded)).containsOnlyKeys(1L);
  }

  // ---- 메모리 ----

  @Test
  void 찾은_사진은_10분_동안_다시_부르지_않고_그_뒤에는_다시_찾는다() {
    PlaceMapPhotoFinder finder = finder();
    PlaceRecommendationStore.Loaded loaded = loaded(List.of(item(1L, "p1")), Map.of());

    assertThat(finder.find(loaded)).containsOnlyKeys(1L);
    clock.advance(Duration.ofMinutes(9));
    // 같은 장소면 다른 추천(다른 항목 id)이어도 메모리를 쓴다
    assertThat(finder.find(loaded(List.of(item(77L, " P1 ")), Map.of()))).containsOnlyKeys(77L);
    verify(client, times(1)).placeId(anyString(), anyDouble(), anyDouble());
    verify(client, times(1)).photoUri(anyString(), anyInt());

    clock.advance(Duration.ofMinutes(1));
    assertThat(finder.find(loaded)).containsOnlyKeys(1L);
    verify(client, times(2)).photoUri(anyString(), anyInt());
  }

  @Test
  void 사진이_없는_장소는_6시간_동안_다시_찾지_않는다() {
    given(client.firstPhoto(anyString())).willReturn(Optional.empty());
    PlaceMapPhotoFinder finder = finder();
    PlaceRecommendationStore.Loaded loaded = loaded(List.of(item(1L, "p1")), Map.of());

    assertThat(finder.find(loaded)).isEmpty();
    clock.advance(Duration.ofHours(6).minusSeconds(1));
    assertThat(finder.find(loaded)).isEmpty();
    verify(client, times(1)).firstPhoto(anyString());

    clock.advance(Duration.ofSeconds(1));
    assertThat(finder.find(loaded)).isEmpty();
    verify(client, times(2)).firstPhoto(anyString());
    verify(client, never()).photoUri(anyString(), anyInt());
  }

  @Test
  void 메모리가_차면_가장_먼저_만료될_결과를_지운다() {
    PlaceMapPhotoFinder finder =
        new PlaceMapPhotoFinder(client, config(true, 900, 3_000), clock, 2);

    finder.find(loaded(List.of(item(1L, "p1")), Map.of()));
    clock.advance(Duration.ofSeconds(1));
    finder.find(loaded(List.of(item(2L, "p2")), Map.of()));
    clock.advance(Duration.ofSeconds(1));
    finder.find(loaded(List.of(item(3L, "p3")), Map.of()));

    // p2, p3는 남아 있고 p1은 지워져 다시 찾는다
    finder.find(loaded(List.of(item(2L, "p2"), item(3L, "p3")), Map.of()));
    verify(client, times(3)).photoUri(anyString(), anyInt());
    finder.find(loaded(List.of(item(1L, "p1")), Map.of()));
    verify(client, times(2)).photoUri(photoName("id-p1"), 480);
  }

  @Test
  void 메모리가_차면_사진_없는_결과를_사진보다_먼저_지운다() {
    given(client.firstPhoto("id-p1")).willReturn(Optional.empty());
    given(client.firstPhoto("id-p3")).willReturn(Optional.empty());
    PlaceMapPhotoFinder finder =
        new PlaceMapPhotoFinder(client, config(true, 900, 3_000), clock, 2);

    // p1은 사진이 없고(오래 기억), p2는 사진이 있다(짧게 기억). 만료는 p2가 더 이르다
    finder.find(loaded(List.of(item(1L, "p1")), Map.of()));
    finder.find(loaded(List.of(item(2L, "p2")), Map.of()));
    finder.find(loaded(List.of(item(3L, "p3")), Map.of()));

    // 유료 호출로 얻은 p2의 사진은 남아 있어 다시 부르지 않는다
    assertThat(finder.find(loaded(List.of(item(2L, "p2")), Map.of()))).containsOnlyKeys(2L);
    verify(client, times(1)).photoUri(anyString(), anyInt());
    // 지워진 것은 사진 없는 p1이다
    finder.find(loaded(List.of(item(1L, "p1")), Map.of()));
    verify(client, times(2)).firstPhoto("id-p1");
  }

  // ---- 동시 호출 · 기한 ----

  @Test
  void 같은_장소를_동시에_찾아도_유료_호출은_한_번이다() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    willAnswer(
            inv -> {
              entered.countDown();
              release.await(5, TimeUnit.SECONDS);
              return Optional.of(photoUri(inv.getArgument(0)));
            })
        .given(client)
        .photoUri(anyString(), anyInt());
    PlaceMapPhotoFinder finder = finder();
    int callers = 8;
    CountDownLatch started = new CountDownLatch(callers);
    List<Future<Map<Long, MapPhoto>>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(callers)) {
      for (long id = 1; id <= callers; id++) {
        long itemId = id;
        results.add(
            pool.submit(() -> {
              started.countDown();
              return finder.find(loaded(List.of(item(itemId, "p1")), Map.of()));
            }));
      }
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      // 나머지 요청이 같은 조회에 붙을 틈을 준다
      Thread.sleep(200);
      release.countDown();
      for (int i = 0; i < callers; i++) {
        assertThat(results.get(i).get(5, TimeUnit.SECONDS)).containsOnlyKeys(i + 1L);
      }
    }

    verify(client, times(1)).placeId(anyString(), anyDouble(), anyDouble());
    verify(client, times(1)).photoUri(anyString(), anyInt());
  }

  @Test
  void 기한을_넘기면_그때까지_찾은_사진만_주고_늦게_끝난_조회는_다음_응답에_쓴다() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch finished = new CountDownLatch(1);
    willAnswer(
            inv -> {
              release.await(10, TimeUnit.SECONDS);
              finished.countDown();
              return Optional.of(photoUri(inv.getArgument(0)));
            })
        .given(client)
        .photoUri(photoName("id-slow"), 480);
    PlaceMapPhotoFinder finder =
        new PlaceMapPhotoFinder(client, config(true, 900, 500), clock, 100);
    PlaceRecommendationStore.Loaded loaded =
        loaded(List.of(item(1L, "slow"), item(2L, "fast")), Map.of());

    long startedAt = System.nanoTime();
    Map<Long, MapPhoto> first = finder.find(loaded);
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

    assertThat(first).containsOnlyKeys(2L);
    assertThat(elapsedMillis).isLessThan(3_000);

    release.countDown();
    assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
    // 늦게 끝난 조회가 메모리에 들어갈 때까지 잠깐 기다린다(아직 진행 중이면 같은 조회에 붙는다)
    Map<Long, MapPhoto> second = Map.of();
    for (int i = 0; i < 50 && !second.containsKey(1L); i++) {
      second = finder.find(loaded);
      Thread.sleep(20);
    }
    assertThat(second).containsOnlyKeys(1L, 2L);
    verify(client, times(1)).photoUri(photoName("id-slow"), 480);
    verify(client, times(1)).photoUri(photoName("id-fast"), 480);
  }

  // ---- 응답을 깨뜨리지 않는다 ----

  @Test
  void 무슨_일이_있어도_예외를_던지지_않는다() {
    PlaceMapPhotoFinder finder = finder();
    PlaceRecommendationStore.Loaded loaded =
        loaded(List.of(item(1L, "p1"), item(2L, "p2"), item(3L, "p3")), Map.of());
    given(client.placeId(eq("p1"), anyDouble(), anyDouble()))
        .willThrow(new IllegalStateException("boom"));
    given(client.firstPhoto("id-p2")).willReturn(null);

    assertThat(finder.find(loaded)).containsOnlyKeys(3L);
    assertThat(finder.find(null)).isEmpty();
    assertThat(finder.find(new PlaceRecommendationStore.Loaded(null, null, null, null, null)))
        .isEmpty();

    given(client.enabled()).willThrow(new IllegalStateException("boom"));
    assertThatCode(() -> finder.find(loaded)).doesNotThrowAnyException();
    assertThat(finder.find(loaded)).isEmpty();
  }

  @Test
  void 꺼져_있으면_아무것도_부르지_않는다() {
    PlaceRecommendationStore.Loaded loaded = loaded(List.of(item(1L, "p1")), Map.of());

    // 설정에서 껐다
    assertThat(new PlaceMapPhotoFinder(client, config(false, 900, 3_000), clock, 100).find(loaded))
        .isEmpty();
    // 월 한도가 0이다
    assertThat(new PlaceMapPhotoFinder(client, config(true, 0, 3_000), clock, 100).find(loaded))
        .isEmpty();
    // 키가 없어 client가 꺼져 있다
    given(client.enabled()).willReturn(false);
    assertThat(finder().find(loaded)).isEmpty();

    verify(client, never()).placeId(anyString(), anyDouble(), anyDouble());
    verify(client, never()).firstPhoto(any());
    verify(client, never()).photoUri(any(), anyInt());
  }

  private PlaceMapPhotoFinder finder() {
    return new PlaceMapPhotoFinder(client, config(true, 900, 3_000), clock, 100);
  }

  private static TrupassProperties.GooglePhoto config(
      boolean enabled, int monthlyLimit, long timeoutMillis) {
    return new TrupassProperties.GooglePhoto(
        enabled,
        monthlyLimit,
        100,
        Duration.ofMinutes(10),
        Duration.ofHours(6),
        Duration.ofDays(30),
        480,
        Duration.ofMillis(timeoutMillis));
  }

  private static String photoName(String placeId) {
    return "places/" + placeId + "/photos/ph";
  }

  private static String photoUri(String photoName) {
    return "https://lh3.googleusercontent.com/" + photoName;
  }

  private static PlaceRecommendationStore.Loaded loaded(
      List<PlaceRecommendationItem> items, Map<Long, List<PlaceRecommendationReview>> reviews) {
    return new PlaceRecommendationStore.Loaded(null, List.of(), items, List.of(), reviews);
  }

  private static PlaceRecommendationItem item(Long id, String name) {
    return item(id, name, 35.7154, 139.7758);
  }

  private static PlaceRecommendationItem item(
      Long id, String name, double latitude, double longitude) {
    PlaceRecommendationItem item =
        new PlaceRecommendationItem(
            1L,
            "sight",
            1,
            1L,
            "r-1",
            name,
            null,
            null,
            "미술관",
            "이유",
            null,
            "art_museum",
            latitude,
            longitude,
            437,
            null,
            null,
            List.of());
    if (id != null) {
      ReflectionTestUtils.setField(item, "id", id);
    }
    return item;
  }

  private static PlaceRecommendationReview review(Long itemId, String thumbnailUrl) {
    return new PlaceRecommendationReview(
        itemId, 1, "https://blog.example/review", "후기", "blog.example", thumbnailUrl, null, null);
  }

  private static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration amount) {
      now = now.plus(amount);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
