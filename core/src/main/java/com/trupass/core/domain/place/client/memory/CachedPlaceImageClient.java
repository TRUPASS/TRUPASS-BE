package com.trupass.core.domain.place.client.memory;

import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * 장소 대표 사진 검색 결과를 서버 메모리에 두고, 같은 검색어의 요청에 다시 쓴다({@link CachedReviewLinkClient}와 같은 이유 · 같은 시간).
 *
 * <p>DB에 쓰지 않고 이 객체의 메모리에만 둔다. 두는 시간은 {@code trupass.places.review-cache-ttl}(기본 48시간)이고, 후기를 다시 찾을
 * 때도 메모리에 남아 있으면 검색 API를 다시 부르지 않는다. 결과는 그대로 화면 표시 전용이다({@link PlaceImageClient}).
 *
 * <ul>
 *   <li>사진을 못 찾은 결과(빈 값)는 짧게({@link #EMPTY_TTL}, {@code ttl}이 더 짧으면 {@code ttl}) 둔다. 사진도 후기 썸네일도 없는
 *       장소는 Google 사진({@code PlaceMapPhotoFinder}, 유료) 대상이라, "없음"을 오래 두면 후기를 다시 찾을 때도 "없음"이 그대로 남아
 *       유료 호출이 이어진다.
 *   <li>실패(예외)는 기억하지 않고 그대로 던진다. 다음 요청은 다시 부른다.
 *   <li>같은 검색을 동시에 찾으면 한 번만 부른다.
 * </ul>
 */
public final class CachedPlaceImageClient implements PlaceImageClient {
  static final int MAX_REMEMBERED = 2_000;
  static final Duration EMPTY_TTL = Duration.ofHours(6);

  private final PlaceImageClient delegate;
  private final Duration ttl;
  private final Duration emptyTtl;
  private final ExpiringMemory<String, Optional<PlaceClientResDTO.PlaceImage>> memory;

  /**
   * @param delegate 실제로 검색하는 client.
   * @param ttl 찾은 사진을 메모리에 두는 시간.
   */
  public CachedPlaceImageClient(PlaceImageClient delegate, Duration ttl, Clock clock) {
    this.delegate = delegate;
    this.ttl = ttl;
    this.emptyTtl = ttl == null || ttl.compareTo(EMPTY_TTL) < 0 ? ttl : EMPTY_TTL;
    this.memory = new ExpiringMemory<>(clock, MAX_REMEMBERED);
  }

  @Override
  public Optional<PlaceClientResDTO.PlaceImage> search(String query) {
    if (query == null) {
      // 열쇠를 만들 수 없는 요청은 그대로 넘긴다.
      return delegate.search(null);
    }
    return memory.get(
        SearchKeys.of(query),
        () -> {
          Optional<PlaceClientResDTO.PlaceImage> found = delegate.search(query);
          return found == null ? Optional.empty() : found;
        },
        found -> found.isPresent() ? ttl : emptyTtl);
  }
}
