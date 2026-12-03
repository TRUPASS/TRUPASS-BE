package com.trupass.core.domain.place.client.memory;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * 후기 원문의 대표 이미지 주소({@code og:image})를 서버 메모리에 두고, 같은 주소의 요청에 다시 쓴다. 후기를 다시 찾을 때마다 같은 원문 페이지를 또 읽지
 * 않게 한다.
 *
 * <p>DB에 쓰지 않고 이 객체의 메모리에만 둔다. 두는 시간은 {@code trupass.places.review-cache-ttl}(기본 48시간)이다.
 *
 * <ul>
 *   <li>대표 이미지를 찾았으면 {@code ttl} 동안 둔다.
 *   <li>못 찾았으면 짧게({@link #EMPTY_TTL}, {@code ttl}이 더 짧으면 {@code ttl}) 둔다. {@link
 *       LinkPreviewClient}는 실패해도 빈 값을 주어 "이미지가 없는 글"과 "잠깐 실패"를 나눌 수 없으므로, 오래 두면 잠깐의 실패가 오래 남는다.
 *   <li>같은 주소를 동시에 찾으면 한 번만 읽는다.
 * </ul>
 */
public final class CachedLinkPreviewClient implements LinkPreviewClient {
  static final int MAX_REMEMBERED = 2_000;
  static final Duration EMPTY_TTL = Duration.ofMinutes(10);

  private final LinkPreviewClient delegate;
  private final Duration ttl;
  private final Duration emptyTtl;
  private final ExpiringMemory<String, Optional<String>> memory;

  /**
   * @param delegate 실제로 원문을 읽는 client.
   * @param ttl 찾은 대표 이미지 주소를 메모리에 두는 시간.
   */
  public CachedLinkPreviewClient(LinkPreviewClient delegate, Duration ttl, Clock clock) {
    this.delegate = delegate;
    this.ttl = ttl;
    this.emptyTtl = ttl == null || ttl.compareTo(EMPTY_TTL) < 0 ? ttl : EMPTY_TTL;
    this.memory = new ExpiringMemory<>(clock, MAX_REMEMBERED);
  }

  @Override
  public Optional<String> imageOf(String pageUrl) {
    if (pageUrl == null) {
      // 열쇠를 만들 수 없는 요청은 그대로 넘긴다.
      return delegate.imageOf(null);
    }
    return memory.get(
        pageUrl.strip(),
        () -> {
          Optional<String> found = delegate.imageOf(pageUrl);
          return found == null ? Optional.empty() : found;
        },
        found -> found.isPresent() ? ttl : emptyTtl);
  }
}
