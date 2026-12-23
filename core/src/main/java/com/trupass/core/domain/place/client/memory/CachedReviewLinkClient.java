package com.trupass.core.domain.place.client.memory;

import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * 후기 검색 결과를 서버 메모리에 두고, 같은 검색어 · 같은 건수의 요청에 다시 쓴다. 수정 요청으로 추천을 다시 만들 때 겹치는 장소와, 저장한 후기를 다시 찾을 때
 * 공급사를 또 부르지 않게 한다.
 *
 * <p>DB에 쓰지 않고 이 객체의 메모리에만 둔다(서버를 다시 띄우면 비워진다). 두는 시간은 {@code trupass.places.review-cache-ttl}(기본
 * 48시간)이다. 저장한 후기를 {@code review-ttl}(24시간) 뒤 다시 찾을 때도 메모리에 남아 있으면 검색 API를 다시 부르지 않으므로, 화면의 후기는 최대
 * {@code review-ttl + review-cache-ttl} 전 결과일 수 있다. 결과는 그대로 화면 표시 전용이다({@link ReviewLinkClient}).
 *
 * <ul>
 *   <li>빈 목록은 짧게({@link #EMPTY_TTL}, {@code ttl}이 더 짧으면 {@code ttl}) 둔다. 후기 썸네일도 사진도 없는 장소는 Google
 *       사진({@code PlaceMapPhotoFinder}, 유료) 대상이라, "없음"을 오래 두면 후기를 다시 찾을 때도 "없음"이 그대로 남는다.
 *   <li>실패(예외)는 기억하지 않고 그대로 던진다. 다음 요청은 다시 부른다.
 *   <li>같은 검색을 동시에 찾으면 한 번만 부른다.
 * </ul>
 */
public final class CachedReviewLinkClient implements ReviewLinkClient {
  static final int MAX_REMEMBERED = 2_000;
  static final Duration EMPTY_TTL = Duration.ofHours(6);

  /**
   * @param query 다듬은 검색어({@link SearchKeys#of}).
   */
  private record Key(String query, int limit) {}

  private final ReviewLinkClient delegate;
  private final Duration ttl;
  private final Duration emptyTtl;
  private final ExpiringMemory<Key, List<PlaceClientResDTO.ReviewLink>> memory;

  /**
   * @param delegate 실제로 검색하는 client.
   * @param ttl 찾은 후기를 메모리에 두는 시간.
   */
  public CachedReviewLinkClient(ReviewLinkClient delegate, Duration ttl, Clock clock) {
    this.delegate = delegate;
    this.ttl = ttl;
    this.emptyTtl = ttl == null || ttl.compareTo(EMPTY_TTL) < 0 ? ttl : EMPTY_TTL;
    this.memory = new ExpiringMemory<>(clock, MAX_REMEMBERED);
  }

  @Override
  public List<PlaceClientResDTO.ReviewLink> search(PlaceClientReqDTO.ReviewSearch request) {
    if (request == null || request.query() == null) {
      // 열쇠를 만들 수 없는 요청은 그대로 넘긴다.
      return delegate.search(request);
    }
    return memory.get(
        new Key(SearchKeys.of(request.query()), request.limit()),
        () -> {
          List<PlaceClientResDTO.ReviewLink> found = delegate.search(request);
          return found == null ? null : List.copyOf(found);
        },
        found -> found.isEmpty() ? emptyTtl : ttl);
  }
}
