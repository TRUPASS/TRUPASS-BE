package com.trupass.core.domain.place.client.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CachedReviewLinkClientTest {
  private static final Duration TTL = Duration.ofHours(6);

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
  private final ReviewLinkClient delegate = mock(ReviewLinkClient.class);
  private final CachedReviewLinkClient client = new CachedReviewLinkClient(delegate, TTL, clock);

  @Test
  void 같은_검색어는_앞뒤_연속_공백이_달라도_한_번만_부른다() {
    given(delegate.search(any())).willReturn(List.of(link("https://blog.example/1")));

    List<PlaceClientResDTO.ReviewLink> first = client.search(request("도쿄 국립서양미술관", 3));
    List<PlaceClientResDTO.ReviewLink> second = client.search(request("  도쿄   국립서양미술관 ", 3));
    List<PlaceClientResDTO.ReviewLink> third = client.search(request("도쿄\t국립서양미술관", 3));

    assertThat(first).containsExactly(link("https://blog.example/1"));
    assertThat(second).isEqualTo(first);
    assertThat(third).isEqualTo(first);
    // 다듬은 검색어는 열쇠에만 쓰고, 공급사에는 받은 요청을 그대로 넘긴다.
    verify(delegate, times(1)).search(any());
    verify(delegate).search(request("도쿄 국립서양미술관", 3));
  }

  @Test
  void 받은_요청을_다듬지_않고_그대로_넘긴다() {
    given(delegate.search(any())).willReturn(List.of());

    client.search(request("  도쿄   국립서양미술관 ", 3));

    verify(delegate).search(request("  도쿄   국립서양미술관 ", 3));
  }

  @Test
  void limit이_다르면_따로_부른다() {
    given(delegate.search(request("도쿄 국립서양미술관", 3)))
        .willReturn(List.of(link("https://blog.example/1")));
    given(delegate.search(request("도쿄 국립서양미술관", 5)))
        .willReturn(List.of(link("https://blog.example/1"), link("https://blog.example/2")));

    assertThat(client.search(request("도쿄 국립서양미술관", 3))).hasSize(1);
    assertThat(client.search(request("도쿄 국립서양미술관", 5))).hasSize(2);
    assertThat(client.search(request("도쿄 국립서양미술관", 3))).hasSize(1);

    verify(delegate, times(2)).search(any());
  }

  @Test
  void 검색어가_다르거나_대소문자가_다르면_따로_부른다() {
    given(delegate.search(any())).willReturn(List.of());

    client.search(request("도쿄 Ueno", 3));
    client.search(request("도쿄 ueno", 3));
    client.search(request("도쿄 우에노", 3));

    verify(delegate, times(3)).search(any());
  }

  @Test
  void 실패는_기억하지_않고_그대로_던지며_다음에는_다시_부른다() {
    GeneralException failure = new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED);
    given(delegate.search(any()))
        .willThrow(failure)
        .willReturn(List.of(link("https://blog.example/1")));

    Throwable thrown = catchThrowable(() -> client.search(request("도쿄 국립서양미술관", 3)));

    assertThat(thrown).isSameAs(failure);
    assertThat(((GeneralException) thrown).getErrorCode())
        .isEqualTo(PlaceErrorCode.REVIEW_SEARCH_FAILED);
    assertThat(client.search(request("도쿄 국립서양미술관", 3))).hasSize(1);
    assertThat(client.search(request("도쿄 국립서양미술관", 3))).hasSize(1);
    verify(delegate, times(2)).search(any());
  }

  @Test
  void 빈_목록도_기억한다() {
    given(delegate.search(any())).willReturn(List.of());

    assertThat(client.search(request("도쿄 어딘가", 3))).isEmpty();
    assertThat(client.search(request("도쿄 어딘가", 3))).isEmpty();

    verify(delegate, times(1)).search(any());
  }

  @Test
  void 두는_시간이_지나면_다시_부른다() {
    given(delegate.search(any()))
        .willReturn(List.of(link("https://blog.example/old")))
        .willReturn(List.of(link("https://blog.example/new")));

    client.search(request("도쿄 국립서양미술관", 3));
    clock.advance(TTL.minusSeconds(1));
    assertThat(client.search(request("도쿄 국립서양미술관", 3)))
        .containsExactly(link("https://blog.example/old"));
    clock.advance(Duration.ofSeconds(1));

    assertThat(client.search(request("도쿄 국립서양미술관", 3)))
        .containsExactly(link("https://blog.example/new"));
    verify(delegate, times(2)).search(any());
  }

  @Test
  void 찾은_후기는_48시간_두어도_빈_목록은_6시간_뒤_다시_부른다() {
    Duration longTtl = Duration.ofHours(48);
    CachedReviewLinkClient longClient = new CachedReviewLinkClient(delegate, longTtl, clock);
    given(delegate.search(request("도쿄 어딘가", 3)))
        .willReturn(List.of())
        .willReturn(List.of(link("https://blog.example/new")));
    given(delegate.search(request("도쿄 국립서양미술관", 3)))
        .willReturn(List.of(link("https://blog.example/1")));

    longClient.search(request("도쿄 어딘가", 3));
    longClient.search(request("도쿄 국립서양미술관", 3));
    clock.advance(CachedReviewLinkClient.EMPTY_TTL.minusSeconds(1));
    assertThat(longClient.search(request("도쿄 어딘가", 3))).isEmpty();
    clock.advance(Duration.ofSeconds(1));

    // "없음"만 다시 묻고, 찾은 후기는 48시간이 되기 전까지 그대로 쓴다.
    assertThat(longClient.search(request("도쿄 어딘가", 3)))
        .containsExactly(link("https://blog.example/new"));
    clock.advance(longTtl.minus(CachedReviewLinkClient.EMPTY_TTL).minusSeconds(1));
    assertThat(longClient.search(request("도쿄 국립서양미술관", 3)))
        .containsExactly(link("https://blog.example/1"));
    verify(delegate, times(2)).search(request("도쿄 어딘가", 3));
    verify(delegate, times(1)).search(request("도쿄 국립서양미술관", 3));
  }

  @Test
  void 기억한_목록은_공급사가_준_목록을_바꿔도_그대로이고_고칠_수_없다() {
    List<PlaceClientResDTO.ReviewLink> mutable =
        new ArrayList<>(List.of(link("https://blog.example/1")));
    given(delegate.search(any())).willReturn(mutable);

    List<PlaceClientResDTO.ReviewLink> found = client.search(request("도쿄 국립서양미술관", 3));
    mutable.clear();

    assertThat(client.search(request("도쿄 국립서양미술관", 3)))
        .containsExactly(link("https://blog.example/1"));
    assertThatThrownBy(() -> found.add(link("https://blog.example/2")))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private static PlaceClientReqDTO.ReviewSearch request(String query, int limit) {
    return new PlaceClientReqDTO.ReviewSearch(query, limit);
  }

  private static PlaceClientResDTO.ReviewLink link(String url) {
    return new PlaceClientResDTO.ReviewLink(
        url, "후기", "요약", "blog.example", "https://search1.kakaocdn.net/t", null);
  }
}
