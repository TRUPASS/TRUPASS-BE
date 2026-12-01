package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 장소마다 표시 전용 후기를 찾고, 썸네일이 없는 후기는 원문 {@code og:image}로 채운다. 같은 검색어로 장소 대표 사진도 동시에 찾는다. 장소 추천을 만들 때와,
 * 저장한 후기가 오래돼 다시 찾을 때 같이 쓴다.
 *
 * <p>후기와 사진은 받은 그대로 화면에만 낸다. LLM 입력과 순위 계산에 쓰지 않는다({@link ReviewLinkClient}, {@link
 * PlaceImageClient}). 외부 호출이라 트랜잭션 밖에서 부른다(규칙 6).
 */
@Component
class PlaceReviewFinder {
  static final int REVIEWS_PER_PLACE = 3;
  static final int MAX_THUMBNAIL_FETCHES = 16;
  private static final Logger log = LoggerFactory.getLogger(PlaceReviewFinder.class);

  /**
   * 후기를 찾을 장소 하나.
   *
   * @param key 결과를 돌려받을 열쇠(장소 id, 저장한 항목 id 등).
   * @param query 검색어. 보통 "도시 한국어 이름"(예: "도쿄 국립서양미술관")이다.
   */
  record Target<K>(K key, String query) {}

  /**
   * @param reviews 장소마다 찾은 후기. 실패한 장소는 빈 목록이다.
   * @param failed 후기 검색이 실패한 장소 수. 사진 검색 실패는 세지 않는다.
   * @param photos 장소마다 찾은 대표 사진. 못 찾았거나 사진 검색이 실패했으면 빈 값이다(다시 찾을 때 이전 사진을 남기지 않는다).
   */
  record Found<K>(
      Map<K, List<PlaceResDTO.Review>> reviews,
      int failed,
      Map<K, Optional<PlaceClientResDTO.PlaceImage>> photos) {

    /** 아무것도 찾지 않았다(장소가 없거나 후기 검색을 끈 경우). */
    static <K> Found<K> none() {
      return new Found<>(Map.of(), 0, Map.of());
    }
  }

  private final ReviewLinkClient reviewLinkClient;
  private final LinkPreviewClient linkPreviewClient;
  private final PlaceImageClient placeImageClient;

  PlaceReviewFinder(
      ReviewLinkClient reviewLinkClient,
      LinkPreviewClient linkPreviewClient,
      PlaceImageClient placeImageClient) {
    this.reviewLinkClient = reviewLinkClient;
    this.linkPreviewClient = linkPreviewClient;
    this.placeImageClient = placeImageClient;
  }

  /**
   * 장소마다 후기와 대표 사진을 찾는다(모두 동시에). {@code thumbnails}면 썸네일이 없는 후기의 원문 대표 이미지를 {@value
   * #MAX_THUMBNAIL_FETCHES}건까지 읽는다.
   */
  <K> Found<K> find(List<Target<K>> targets, boolean thumbnails) {
    if (targets.isEmpty()) {
      return Found.none();
    }
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      Map<K, CompletableFuture<Optional<List<PlaceClientResDTO.ReviewLink>>>> futures =
          new LinkedHashMap<>();
      Map<K, CompletableFuture<Optional<PlaceClientResDTO.PlaceImage>>> photoFutures =
          new LinkedHashMap<>();
      for (Target<K> target : targets) {
        futures.put(
            target.key(), CompletableFuture.supplyAsync(() -> search(target.query()), executor));
        photoFutures.put(
            target.key(), CompletableFuture.supplyAsync(() -> photo(target.query()), executor));
      }
      Map<K, List<PlaceClientResDTO.ReviewLink>> links = new LinkedHashMap<>();
      int failed = 0;
      for (var entry : futures.entrySet()) {
        Optional<List<PlaceClientResDTO.ReviewLink>> found = entry.getValue().join();
        if (found.isEmpty()) {
          failed++;
        }
        links.put(entry.getKey(), found.orElse(List.of()));
      }
      Map<String, String> ogImages = thumbnails ? ogImages(links, executor) : Map.of();
      Map<K, List<PlaceResDTO.Review>> reviews = new LinkedHashMap<>();
      links.forEach((key, list) -> reviews.put(key, toReviews(list, ogImages)));
      Map<K, Optional<PlaceClientResDTO.PlaceImage>> photos = new LinkedHashMap<>();
      photoFutures.forEach((key, future) -> photos.put(key, future.join()));
      return new Found<>(reviews, failed, photos);
    }
  }

  /** 대표 사진. 결과가 없거나 검색이 실패하면 빈 값이다. 실패해도 후기 실패 수에 세지 않는다. */
  private Optional<PlaceClientResDTO.PlaceImage> photo(String query) {
    try {
      Optional<PlaceClientResDTO.PlaceImage> found = placeImageClient.search(query);
      return found == null ? Optional.empty() : found;
    } catch (RuntimeException e) {
      log.debug("photo search failed: {}", e.toString());
      return Optional.empty();
    }
  }

  private Optional<List<PlaceClientResDTO.ReviewLink>> search(String query) {
    try {
      return Optional.of(
          reviewLinkClient.search(new PlaceClientReqDTO.ReviewSearch(query, REVIEWS_PER_PLACE)));
    } catch (RuntimeException e) {
      log.debug("review search failed: {}", e.toString());
      return Optional.empty();
    }
  }

  /** 썸네일이 없는 후기의 원문 대표 이미지. 호출 수를 {@value #MAX_THUMBNAIL_FETCHES}건으로 묶는다. */
  private <K> Map<String, String> ogImages(
      Map<K, List<PlaceClientResDTO.ReviewLink>> links, ExecutorService executor) {
    List<String> urls =
        links.values().stream()
            .flatMap(List::stream)
            .filter(link -> link.thumbnailUrl() == null)
            .map(PlaceClientResDTO.ReviewLink::url)
            .distinct()
            .limit(MAX_THUMBNAIL_FETCHES)
            .toList();
    Map<String, CompletableFuture<Optional<String>>> futures = new LinkedHashMap<>();
    for (String url : urls) {
      futures.put(
          url, CompletableFuture.supplyAsync(() -> linkPreviewClient.imageOf(url), executor));
    }
    Map<String, String> images = new LinkedHashMap<>();
    futures.forEach((url, future) -> future.join().ifPresent(image -> images.put(url, image)));
    return images;
  }

  private static List<PlaceResDTO.Review> toReviews(
      List<PlaceClientResDTO.ReviewLink> links, Map<String, String> ogImages) {
    List<PlaceResDTO.Review> reviews = new ArrayList<>();
    for (PlaceClientResDTO.ReviewLink link : links) {
      String og = ogImages.get(link.url());
      String thumbnail = link.thumbnailUrl() != null ? link.thumbnailUrl() : og;
      String source = link.thumbnailUrl() != null ? "search" : og != null ? "og:image" : null;
      reviews.add(
          new PlaceResDTO.Review(
              link.url(), link.title(), link.siteName(), thumbnail, source, link.postedAt()));
    }
    return List.copyOf(reviews);
  }
}
