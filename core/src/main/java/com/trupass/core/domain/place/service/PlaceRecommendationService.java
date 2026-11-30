package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.service.CityCatalog;
import com.trupass.core.domain.search.service.SelectedStayFinder;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * 장소 추천 공개 API. 검색 결과에서 지금 고른 조합의 숙소를 기준으로 주변 장소를 고르고 저장한다.
 *
 * <ul>
 *   <li>{@link #recommend}: 새로 찾는다. 장소 화면의 수정 요청은 앞서 보낸 수정 요청에 이어 붙여 적용한다(항공·숙소 선택은 그대로다).
 *   <li>{@link #latest}: 가장 최근 추천을 읽는다. 표시 전용 후기는 정해 둔 시간({@code trupass.places.review-ttl})이 지났으면
 *       다시 찾는다.
 * </ul>
 *
 * <p>이 클래스는 트랜잭션을 열지 않는다. 숙소 읽기 · 저장은 각자 짧은 트랜잭션이고, 웹 검색 · AI · 후기 검색은 그 밖에서 한다(규칙 6).
 */
@Service
public class PlaceRecommendationService {
  private static final Logger log = LoggerFactory.getLogger(PlaceRecommendationService.class);

  /** LLM에 넘기는 수정 요청 수. 오래된 것부터 뺀다. */
  static final int MAX_REVISIONS = 5;

  private final SelectedStayFinder selectedStayFinder;
  private final PlaceSearchService placeSearchService;
  private final PlaceRecommendationStore store;
  private final PlaceRateLimiter rateLimiter;
  private final PlaceReviewFinder reviewFinder;
  private final CityCatalog cityCatalog;
  private final Clock clock;
  private final Duration reviewTtl;

  public PlaceRecommendationService(
      SelectedStayFinder selectedStayFinder,
      PlaceSearchService placeSearchService,
      PlaceRecommendationStore store,
      PlaceRateLimiter rateLimiter,
      PlaceReviewFinder reviewFinder,
      CityCatalog cityCatalog,
      Clock clock,
      TrupassProperties properties) {
    this.selectedStayFinder = selectedStayFinder;
    this.placeSearchService = placeSearchService;
    this.store = store;
    this.rateLimiter = rateLimiter;
    this.reviewFinder = reviewFinder;
    this.cityCatalog = cityCatalog;
    this.clock = clock;
    this.reviewTtl = properties.places().reviewTtl();
  }

  /**
   * 지금 고른 숙소 주변 장소를 찾아 저장한다.
   *
   * <ul>
   *   <li>남의 검색이거나 없는 검색이면 {@code SEARCH404_1}, 검색이 끝나지 않아 조합이 없으면 {@code COMBINATION404_1}.
   *   <li>숙소 좌표가 없으면 {@code PLACE422_2}, 장소 데이터가 없는 도시면 {@code PLACE422_1} · {@code PLACE404_1}.
   *   <li>하루 횟수를 넘으면 {@code PLACE429_1}. 위의 잘못된 요청은 세지 않는다.
   * </ul>
   */
  public PlaceResDTO.Recommendation recommend(
      Long userId, Long searchId, int versionNo, PlaceReqDTO.Recommend request) {
    SelectedStay stay = selectedStayFinder.find(userId, searchId, versionNo);
    if (stay.latitude() == null || stay.longitude() == null) {
      throw new GeneralException(PlaceErrorCode.STAY_LOCATION_MISSING);
    }
    String revision =
        request == null || request.revisionRequest() == null || request.revisionRequest().isBlank()
            ? null
            : request.revisionRequest().strip();
    List<String> revisions = new ArrayList<>(store.revisions(stay.searchVersionId()));
    if (revision != null) {
      revisions.add(revision);
    }
    if (revisions.size() > MAX_REVISIONS) {
      revisions = revisions.subList(revisions.size() - MAX_REVISIONS, revisions.size());
    }
    // 장소 데이터가 없는 도시는 하루 횟수를 세기 전에 거절한다.
    placeSearchService.checkCity(stay.cityCode());
    rateLimiter.acquire(userId);

    PlaceSearchService.Result result =
        placeSearchService.find(
            new PlaceSearchService.PlaceQuery(
                stay.cityCode(),
                stay.latitude(),
                stay.longitude(),
                stay.experienceSentence(),
                revisions,
                null,
                PlaceSearchService.DEFAULT_PER_GROUP,
                null,
                true,
                true,
                true));
    PlaceRecommendationStore.Loaded saved = save(stay, revision, result);
    return PlaceRecommendationMapper.toResponse(saved, stay);
  }

  /** 같은 버전에 동시에 저장하면 번호가 겹친다. 한 번 더 시도하고, 또 겹치면 {@code PLACE409_1}. */
  private PlaceRecommendationStore.Loaded save(
      SelectedStay stay, String revision, PlaceSearchService.Result result) {
    try {
      return store.save(stay, revision, result, clock.instant());
    } catch (DataIntegrityViolationException first) {
      log.info(
          "place recommendation number collided, retrying: version={}", stay.searchVersionId());
      try {
        return store.save(stay, revision, result, clock.instant());
      } catch (DataIntegrityViolationException second) {
        throw new GeneralException(PlaceErrorCode.RECOMMENDATION_CONFLICT, second);
      }
    }
  }

  /**
   * 가장 최근 추천. 아직 없으면 {@code PLACE404_2}. 그 뒤 조합의 숙소를 바꿨으면 {@code hotel.current}가 false다.
   *
   * <p>저장한 후기가 {@code trupass.places.review-ttl}보다 오래됐으면 지우고 다시 찾는다(후기 검색 결과를 오래 두지 않는다).
   */
  public PlaceResDTO.Recommendation latest(Long userId, Long searchId, int versionNo) {
    SelectedStay stay = selectedStayFinder.find(userId, searchId, versionNo);
    PlaceRecommendationStore.Loaded loaded =
        store
            .latest(stay.searchVersionId())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.RECOMMENDATION_NOT_FOUND));
    if (reviewsExpired(loaded.recommendation())) {
      loaded = refreshReviews(loaded);
    }
    return PlaceRecommendationMapper.toResponse(loaded, stay);
  }

  private boolean reviewsExpired(PlaceRecommendation recommendation) {
    Instant fetchedAt = recommendation.getReviewsFetchedAt();
    return fetchedAt == null || fetchedAt.plus(reviewTtl).isBefore(clock.instant());
  }

  /** 후기를 다시 찾는다. 실패한 장소는 후기 없이 둔다(오래된 후기를 남기지 않는다). */
  private PlaceRecommendationStore.Loaded refreshReviews(PlaceRecommendationStore.Loaded loaded) {
    PlaceRecommendation recommendation = loaded.recommendation();
    String city =
        cityCatalog.byCode(recommendation.getCityCode()).map(CityCatalog.City::nameKo).orElse("");
    List<PlaceReviewFinder.Target<Long>> targets = new ArrayList<>();
    for (PlaceRecommendationItem item : loaded.items()) {
      String name = item.getNameKo() != null ? item.getNameKo() : item.getName();
      targets.add(new PlaceReviewFinder.Target<>(item.getId(), (city + " " + name).strip()));
    }
    PlaceReviewFinder.Found<Long> found = reviewFinder.find(targets, true);
    if (found.failed() > 0) {
      log.info(
          "review refresh failed for {} places: recommendation={}",
          found.failed(),
          recommendation.getId());
    }
    Map<Long, List<PlaceRecommendationReview>> reviews =
        store.replaceReviews(recommendation.getId(), found.reviews(), clock.instant());
    return new PlaceRecommendationStore.Loaded(
        recommendation,
        loaded.groups(),
        loaded.items(),
        loaded.sources(),
        reviews,
        loaded.revisions());
  }
}
