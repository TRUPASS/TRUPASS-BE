package com.trupass.core.domain.place.client.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CachedLinkPreviewClientTest {
  private static final Duration TTL = Duration.ofHours(6);
  private static final String PAGE = "https://blog.example/1";
  private static final String IMAGE = "https://img.example/og.jpg";

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
  private final LinkPreviewClient delegate = mock(LinkPreviewClient.class);
  private final CachedLinkPreviewClient client = new CachedLinkPreviewClient(delegate, TTL, clock);

  @Test
  void 같은_주소는_앞뒤_공백이_달라도_한_번만_읽는다() {
    given(delegate.imageOf(any())).willReturn(Optional.of(IMAGE));

    assertThat(client.imageOf(PAGE)).contains(IMAGE);
    assertThat(client.imageOf(" " + PAGE + "\n")).contains(IMAGE);

    verify(delegate, times(1)).imageOf(any());
    verify(delegate).imageOf(PAGE);
  }

  @Test
  void 주소가_다르면_따로_읽는다() {
    given(delegate.imageOf(any())).willReturn(Optional.of(IMAGE));

    client.imageOf(PAGE);
    client.imageOf("https://blog.example/2");
    // 주소는 대소문자를 바꾸지 않는다(경로가 다른 글일 수 있다).
    client.imageOf("https://blog.example/A");
    client.imageOf("https://blog.example/a");

    verify(delegate, times(4)).imageOf(any());
  }

  @Test
  void 찾은_대표_이미지는_ttl_동안_다시_읽지_않는다() {
    given(delegate.imageOf(any()))
        .willReturn(Optional.of(IMAGE))
        .willReturn(Optional.of("https://img.example/new.jpg"));

    client.imageOf(PAGE);
    clock.advance(TTL.minusSeconds(1));
    assertThat(client.imageOf(PAGE)).contains(IMAGE);
    verify(delegate, times(1)).imageOf(any());
    clock.advance(Duration.ofSeconds(1));

    assertThat(client.imageOf(PAGE)).contains("https://img.example/new.jpg");
    verify(delegate, times(2)).imageOf(any());
  }

  @Test
  void 대표_이미지를_못_찾은_주소는_10분_뒤_다시_읽는다() {
    given(delegate.imageOf(any())).willReturn(Optional.empty()).willReturn(Optional.of(IMAGE));

    assertThat(client.imageOf(PAGE)).isEmpty();
    clock.advance(CachedLinkPreviewClient.EMPTY_TTL.minusSeconds(1));
    // 10분 안에는 못 찾은 결과를 그대로 쓴다.
    assertThat(client.imageOf(PAGE)).isEmpty();
    verify(delegate, times(1)).imageOf(any());
    clock.advance(Duration.ofSeconds(1));

    assertThat(client.imageOf(PAGE)).contains(IMAGE);
    verify(delegate, times(2)).imageOf(any());
    assertThat(CachedLinkPreviewClient.EMPTY_TTL).isEqualTo(Duration.ofMinutes(10));
  }

  @Test
  void 못_찾은_결과도_ttl보다_길게_두지_않는다() {
    Duration shortTtl = Duration.ofMinutes(3);
    CachedLinkPreviewClient shortLived = new CachedLinkPreviewClient(delegate, shortTtl, clock);
    given(delegate.imageOf(any())).willReturn(Optional.empty());

    shortLived.imageOf(PAGE);
    clock.advance(shortTtl.minusSeconds(1));
    shortLived.imageOf(PAGE);
    verify(delegate, times(1)).imageOf(any());
    clock.advance(Duration.ofSeconds(1));
    shortLived.imageOf(PAGE);

    verify(delegate, times(2)).imageOf(any());
  }

  @Test
  void 읽는_쪽이_null을_주면_못_찾은_것으로_본다() {
    given(delegate.imageOf(any())).willReturn(null);

    assertThat(client.imageOf(PAGE)).isEmpty();
    assertThat(client.imageOf(PAGE)).isEmpty();

    verify(delegate, times(1)).imageOf(any());
  }
}
