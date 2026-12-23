package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.PlaceRatingClient;
import com.trupass.core.domain.place.client.WalkRouteClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.service.SelectedStayFinder;
import com.trupass.core.domain.search.service.StayGeocoder;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 추천 장소의 평점과 실제 도보 시간(Google Maps). 유료이고 저장할 수 없어서 추천 응답과 나눴다. 화면이 장소를 보여 줄 때 한 번 부르고, 여기서는 아무것도
 * 기억하지 않는다.
 *
 * <p>Google이 실패하거나 한도가 차도 응답은 성공이다. 못 찾은 값은 {@code null}이고, 화면은 추천 응답의 어림값을 그대로 쓴다.
 */
@Service
public class PlaceMapInfoService {
  static final String ATTRIBUTION = "Google Maps";

  /** Google이 도보 경로를 보여 줄 때 함께 보여 주게 한 안내. */
  static final String WALK_NOTICE = "도보 경로는 베타 버전이며 보도나 보행자 길이 빠져 있을 수 있습니다.";

  private static final Logger log = LoggerFactory.getLogger(PlaceMapInfoService.class);

  private final SelectedStayFinder selectedStayFinder;
  private final StayGeocoder stayGeocoder;
  private final PlaceRecommendationStore store;
  private final PlaceRatingClient ratingClient;
  private final WalkRouteClient walkRouteClient;
  private final Duration deadline;

  public PlaceMapInfoService(
      SelectedStayFinder selectedStayFinder,
      StayGeocoder stayGeocoder,
      PlaceRecommendationStore store,
      PlaceRatingClient ratingClient,
      WalkRouteClient walkRouteClient,
      TrupassProperties properties) {
    this.selectedStayFinder = selectedStayFinder;
    this.stayGeocoder = stayGeocoder;
    this.store = store;
    this.ratingClient = ratingClient;
    this.walkRouteClient = walkRouteClient;
    this.deadline = properties.places().googleMapInfo().timeout();
  }

  /**
   * 가장 최근 추천에 있는 장소들의 평점과 도보 시간.
   *
   * @throws GeneralException 추천이 없으면 {@code PLACE404_2}. 남의 검색 등은 추천 읽기와 같다
   */
  public PlaceResDTO.MapInfo find(Long userId, Long searchId, int versionNo) {
    PlaceRecommendationStore.Loaded loaded =
        store
            .latest(selectedStayFinder.find(userId, searchId, versionNo).searchVersionId())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.RECOMMENDATION_NOT_FOUND));
    List<PlaceRecommendationItem> items =
        loaded.items().stream().limit(WalkRouteClient.MAX_DESTINATIONS).toList();

    CompletableFuture<Map<Integer, PlaceClientResDTO.WalkRoute>> walks =
        walkRouteClient.enabled()
            ? start("walk", () -> walks(loaded.recommendation(), items), Map.of())
            : CompletableFuture.completedFuture(Map.of());
    List<CompletableFuture<Optional<PlaceClientResDTO.MapRating>>> ratings = new ArrayList<>();
    for (PlaceRecommendationItem item : items) {
      ratings.add(
          ratingClient.enabled()
              ? start("rating", () -> rating(item), Optional.empty())
              : CompletableFuture.completedFuture(Optional.empty()));
    }
    List<CompletableFuture<?>> all = new ArrayList<>(ratings);
    all.add(walks);
    await(all);

    Map<Integer, PlaceClientResDTO.WalkRoute> routes = walks.getNow(Map.of());
    List<PlaceResDTO.PlaceMapInfo> places = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      PlaceClientResDTO.WalkRoute route = routes.get(i);
      PlaceClientResDTO.MapRating rating = ratings.get(i).getNow(Optional.empty()).orElse(null);
      if (route == null && rating == null) {
        continue;
      }
      Integer minutes = route == null ? null : Math.max(1, Math.ceilDiv(route.seconds(), 60));
      places.add(
          new PlaceResDTO.PlaceMapInfo(
              items.get(i).getDisplayNo(),
              rating == null ? null : rating.rating(),
              rating == null ? null : rating.count(),
              rating == null ? null : rating.pageUrl(),
              minutes,
              minutes == null ? null : "도보 " + minutes + "분",
              route == null ? null : WalkTime.distanceText(route.meters())));
    }
    return new PlaceResDTO.MapInfo(
        loaded.recommendation().getRecommendationNo(),
        ATTRIBUTION,
        routes.isEmpty() ? null : WALK_NOTICE,
        places);
  }

  private Optional<PlaceClientResDTO.MapRating> rating(PlaceRecommendationItem item) {
    return ratingClient.rating(item.getName(), item.getLatitude(), item.getLongitude());
  }

  private Map<Integer, PlaceClientResDTO.WalkRoute> walks(
      PlaceRecommendation recommendation, List<PlaceRecommendationItem> items) {
    Double latitude = recommendation.getLatitude();
    Double longitude = recommendation.getLongitude();
    if (latitude == null || longitude == null) {
      // 공급사가 좌표를 주지 않은 숙소. 추천할 때 찾아 둔 위치 캐시에서 읽는다.
      Optional<SearchClientResDTO.StayLocation> located =
          stayGeocoder.locate(
              recommendation.getStayOfferId(),
              recommendation.getHotelName(),
              recommendation.getCityCode());
      if (located.isEmpty()) {
        return Map.of();
      }
      latitude = located.get().latitude();
      longitude = located.get().longitude();
    }
    return walkRouteClient.walk(
        new PlaceClientReqDTO.Point(latitude, longitude),
        items.stream()
            .map(i -> new PlaceClientReqDTO.Point(i.getLatitude(), i.getLongitude()))
            .toList());
  }

  /** 가상 스레드에서 부른다. 실패하면 {@code fallback}으로 끝난다. */
  private static <T> CompletableFuture<T> start(String what, Supplier<T> task, T fallback) {
    CompletableFuture<T> future = new CompletableFuture<>();
    Thread.startVirtualThread(() -> {
      T result = fallback;
      try {
        result = task.get();
      } catch (GeneralException e) {
        log.debug("place {} skipped: {}", what, e.getErrorCode().getCode());
      } catch (RuntimeException e) {
        log.warn("place {} failed: {}", what, e.getClass().getSimpleName());
      } finally {
        future.complete(result);
      }
    });
    return future;
  }

  /** 기한까지 기다린다. 넘으면 그때까지 끝난 것만 쓴다. */
  private void await(List<CompletableFuture<?>> futures) {
    try {
      CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
          .get(deadline.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      log.info("place map info deadline exceeded");
    } catch (ExecutionException e) {
      log.warn("place map info failed: {}", e.getCause().getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
