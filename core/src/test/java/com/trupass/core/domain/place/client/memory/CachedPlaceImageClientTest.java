package com.trupass.core.domain.place.client.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CachedPlaceImageClientTest {
  private static final Duration TTL = Duration.ofHours(6);

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
  private final PlaceImageClient delegate = mock(PlaceImageClient.class);
  private final CachedPlaceImageClient client = new CachedPlaceImageClient(delegate, TTL, clock);

  @Test
  void 같은_검색어는_앞뒤_연속_공백이_달라도_한_번만_부른다() {
    given(delegate.search(any())).willReturn(Optional.of(photo()));

    assertThat(client.search("도쿄 국립서양미술관")).contains(photo());
    assertThat(client.search("  도쿄   국립서양미술관 ")).contains(photo());

    // 다듬은 검색어는 열쇠에만 쓰고, 공급사에는 받은 검색어를 그대로 넘긴다.
    verify(delegate, times(1)).search(any());
    verify(delegate).search("도쿄 국립서양미술관");
  }

  @Test
  void 받은_검색어를_다듬지_않고_그대로_넘긴다() {
    given(delegate.search(any())).willReturn(Optional.empty());

    client.search("  도쿄   국립서양미술관 ");

    verify(delegate).search("  도쿄   국립서양미술관 ");
  }

  @Test
  void 검색어가_다르면_따로_부른다() {
    given(delegate.search(any())).willReturn(Optional.of(photo()));

    client.search("도쿄 국립서양미술관");
    client.search("도쿄 우에노 공원");

    verify(delegate, times(2)).search(any());
  }

  @Test
  void 실패는_기억하지_않고_그대로_던지며_다음에는_다시_부른다() {
    GeneralException failure = new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    given(delegate.search(any())).willThrow(failure).willReturn(Optional.of(photo()));

    Throwable thrown = catchThrowable(() -> client.search("도쿄 국립서양미술관"));

    assertThat(thrown).isSameAs(failure);
    assertThat(((GeneralException) thrown).getErrorCode())
        .isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    assertThat(client.search("도쿄 국립서양미술관")).contains(photo());
    assertThat(client.search("도쿄 국립서양미술관")).contains(photo());
    verify(delegate, times(2)).search(any());
  }

  @Test
  void 사진을_못_찾은_결과도_기억한다() {
    given(delegate.search(any())).willReturn(Optional.empty());

    assertThat(client.search("도쿄 어딘가")).isEmpty();
    assertThat(client.search("도쿄 어딘가")).isEmpty();

    verify(delegate, times(1)).search(any());
  }

  @Test
  void 공급사가_null을_주면_빈_값으로_보고_기억한다() {
    given(delegate.search(any())).willReturn(null);

    assertThat(client.search("도쿄 어딘가")).isEmpty();
    assertThat(client.search("도쿄 어딘가")).isEmpty();

    verify(delegate, times(1)).search(any());
  }

  @Test
  void 두는_시간이_지나면_다시_부른다() {
    given(delegate.search(any())).willReturn(Optional.empty()).willReturn(Optional.of(photo()));

    client.search("도쿄 국립서양미술관");
    clock.advance(TTL.minusSeconds(1));
    assertThat(client.search("도쿄 국립서양미술관")).isEmpty();
    clock.advance(Duration.ofSeconds(1));

    assertThat(client.search("도쿄 국립서양미술관")).contains(photo());
    verify(delegate, times(2)).search(any());
  }

  @Test
  void 찾은_사진은_48시간_두어도_못_찾은_결과는_6시간_뒤_다시_부른다() {
    Duration longTtl = Duration.ofHours(48);
    CachedPlaceImageClient longClient = new CachedPlaceImageClient(delegate, longTtl, clock);
    given(delegate.search("도쿄 어딘가")).willReturn(Optional.empty()).willReturn(Optional.of(photo()));
    given(delegate.search("도쿄 국립서양미술관")).willReturn(Optional.of(photo()));

    longClient.search("도쿄 어딘가");
    longClient.search("도쿄 국립서양미술관");
    clock.advance(CachedPlaceImageClient.EMPTY_TTL.minusSeconds(1));
    assertThat(longClient.search("도쿄 어딘가")).isEmpty();
    clock.advance(Duration.ofSeconds(1));

    // "없음"만 다시 묻고, 찾은 사진은 48시간이 되기 전까지 그대로 쓴다.
    assertThat(longClient.search("도쿄 어딘가")).contains(photo());
    clock.advance(longTtl.minus(CachedPlaceImageClient.EMPTY_TTL).minusSeconds(1));
    assertThat(longClient.search("도쿄 국립서양미술관")).contains(photo());
    verify(delegate, times(2)).search("도쿄 어딘가");
    verify(delegate, times(1)).search("도쿄 국립서양미술관");
  }

  private static PlaceClientResDTO.PlaceImage photo() {
    return new PlaceClientResDTO.PlaceImage(
        "https://img.example/a.jpg", "https://search1.kakaocdn.net/a", "https://blog.example/a");
  }
}
