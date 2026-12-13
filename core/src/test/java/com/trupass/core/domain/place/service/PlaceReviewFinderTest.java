package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.client.memory.CachedLinkPreviewClient;
import com.trupass.core.domain.place.client.memory.CachedPlaceImageClient;
import com.trupass.core.domain.place.client.memory.CachedReviewLinkClient;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PlaceReviewFinderTest {
  private final ReviewLinkClient reviewLinkClient = mock(ReviewLinkClient.class);
  private final LinkPreviewClient linkPreviewClient = mock(LinkPreviewClient.class);
  private final PlaceImageClient placeImageClient = mock(PlaceImageClient.class);
  private final PlaceReviewFinder finder =
      new PlaceReviewFinder(reviewLinkClient, linkPreviewClient, placeImageClient);

  @Test
  void 사진은_후기와_동시에_찾는다() {
    // 후기 검색은 사진 검색이 시작돼야 끝난다. 차례로 부르면 여기서 막힌다.
    CountDownLatch photoStarted = new CountDownLatch(1);
    given(reviewLinkClient.search(any()))
        .willAnswer(invocation -> {
          assertThat(photoStarted.await(5, TimeUnit.SECONDS)).isTrue();
          return List.of(link("https://blog.example/1"));
        });
    given(placeImageClient.search("도쿄 국립서양미술관"))
        .willAnswer(invocation -> {
          photoStarted.countDown();
          return Optional.of(photo());
        });

    PlaceReviewFinder.Found<Long> found =
        finder.find(List.of(new PlaceReviewFinder.Target<>(1L, "도쿄 국립서양미술관")), false);

    assertThat(found.failed()).isZero();
    assertThat(found.reviews().get(1L)).hasSize(1);
    assertThat(found.photos()).containsEntry(1L, Optional.of(photo()));
  }

  @Test
  void 사진_검색_실패는_후기_실패로_세지_않고_빈_값이다() {
    given(reviewLinkClient.search(any())).willReturn(List.of(link("https://blog.example/1")));
    given(placeImageClient.search("실패"))
        .willThrow(new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED));
    given(placeImageClient.search("없음")).willReturn(Optional.empty());
    given(linkPreviewClient.imageOf(anyString())).willReturn(Optional.empty());

    PlaceReviewFinder.Found<Long> found =
        finder.find(
            List.of(
                new PlaceReviewFinder.Target<>(1L, "실패"), new PlaceReviewFinder.Target<>(2L, "없음")),
            true);

    assertThat(found.failed()).isZero();
    assertThat(found.reviews()).containsOnlyKeys(1L, 2L);
    // 실패한 장소도 찾았는데 없는 장소처럼 빈 값이다(앞 사진을 남기지 않는다).
    assertThat(found.photos())
        .containsEntry(1L, Optional.empty())
        .containsEntry(2L, Optional.empty());
  }

  @Test
  void 후기_검색이_실패해도_사진은_돌려준다() {
    given(reviewLinkClient.search(any()))
        .willThrow(new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED));
    given(placeImageClient.search(any())).willReturn(Optional.of(photo()));

    PlaceReviewFinder.Found<Long> found =
        finder.find(List.of(new PlaceReviewFinder.Target<>(1L, "도쿄")), false);

    assertThat(found.failed()).isEqualTo(1);
    assertThat(found.reviews().get(1L)).isEmpty();
    assertThat(found.photos()).containsEntry(1L, Optional.of(photo()));
  }

  @Test
  void 메모리에_두는_client로_감싸면_같은_장소를_다시_찾아도_공급사를_또_부르지_않는다() {
    // 썸네일이 없는 후기라 원문 대표 이미지도 읽는다.
    PlaceClientResDTO.ReviewLink bare =
        new PlaceClientResDTO.ReviewLink(
            "https://blog.example/1", "후기", "요약", "blog.example", null, null);
    given(reviewLinkClient.search(any())).willReturn(List.of(bare));
    given(placeImageClient.search(anyString())).willReturn(Optional.of(photo()));
    given(linkPreviewClient.imageOf(anyString())).willReturn(Optional.of("https://img.example/og"));
    Clock clock = Clock.systemUTC();
    Duration ttl = Duration.ofHours(6);
    PlaceReviewFinder cached =
        new PlaceReviewFinder(
            new CachedReviewLinkClient(reviewLinkClient, ttl, clock),
            new CachedLinkPreviewClient(linkPreviewClient, ttl, clock),
            new CachedPlaceImageClient(placeImageClient, ttl, clock));
    List<PlaceReviewFinder.Target<Long>> targets =
        List.of(
            new PlaceReviewFinder.Target<>(1L, "도쿄 국립서양미술관"),
            new PlaceReviewFinder.Target<>(2L, "도쿄 우에노 공원"));

    PlaceReviewFinder.Found<Long> first = cached.find(targets, true);
    PlaceReviewFinder.Found<Long> second = cached.find(targets, true);

    assertThat(second).isEqualTo(first);
    assertThat(first.failed()).isZero();
    assertThat(first.reviews().get(1L))
        .singleElement()
        .satisfies(review -> assertThat(review.thumbnailUrl()).isEqualTo("https://img.example/og"));
    assertThat(first.photos()).containsEntry(2L, Optional.of(photo()));
    // 장소마다 후기 한 번 · 사진 한 번, 같은 원문 주소는 한 번만 읽었다.
    verify(reviewLinkClient, times(2)).search(any());
    verify(placeImageClient, times(2)).search(anyString());
    verify(linkPreviewClient, times(1)).imageOf(anyString());
  }

  private static PlaceClientResDTO.ReviewLink link(String url) {
    return new PlaceClientResDTO.ReviewLink(
        url, "후기", "요약", "blog.example", "https://search1.kakaocdn.net/t", null);
  }

  private static PlaceClientResDTO.PlaceImage photo() {
    return new PlaceClientResDTO.PlaceImage(
        "https://img.example/a.jpg", "https://search1.kakaocdn.net/a", "https://blog.example/a");
  }
}
