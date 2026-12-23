package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.service.CityCatalog;
import com.trupass.core.domain.search.service.SelectedStayFinder;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.domain.search.service.StayGeocoder;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * 장소 추천 공개 API. 검색 결과에서 지금 고른 조합의 숙소를 기준으로 주변 장소를 고르고 저장한다.
 *
 * <ul>
 *   <li>{@link #recommend}: 새로 찾는다. 장소 화면의 수정 요청은 앞서 보낸 수정 요청에 이어 붙여 적용한다(항공·숙소 선택은 그대로다).
 *   <li>{@link #latest}: 가장 최근 추천을 읽는다. 표시 전용 후기는 다시 찾을 시각이 지났으면 다시 찾는다.
 *   <li>두 응답 모두, 이미지 검색으로 사진을 못 찾은 장소는 응답을 만들 때 Google Maps 사진을 찾아 싣는다({@link
 *       PlaceMapPhotoFinder}). 그 사진은 저장하지 않는다.
 * </ul>
 *
 * <p>이 클래스는 트랜잭션을 열지 않는다. 숙소 읽기 · 저장은 각자 짧은 트랜잭션이고, 웹 검색 · AI · 후기 검색은 그 밖에서 한다(규칙 6).
 */
@Service
public class PlaceRecommendationService {
  private static final Logger log = LoggerFactory.getLogger(PlaceRecommendationService.class);

  /** 후기 검색에 실패한 장소가 있으면 이만큼 뒤에 다시 찾는다(하루를 기다리지 않는다). */
  static final Duration REVIEW_RETRY_AFTER = Duration.ofMinutes(10);

  /** 후기를 다시 찾는 요청이 이 시간 안에 끝내지 못하면 다른 요청이 이어받는다. */
  static final Duration REVIEW_REFRESH_CLAIM = Duration.ofMinutes(2);

  private final SelectedStayFinder selectedStayFinder;
  private final StayGeocoder stayGeocoder;
  private final PlaceSearchService placeSearchService;
  private final PlaceRecommendationStore store;
  private final PlaceRecommendationLock lock;
  private final PlaceRateLimiter rateLimiter;
  private final PlaceReviewFinder reviewFinder;
  private final PlaceMapPhotoFinder mapPhotoFinder;
  private final CityCatalog cityCatalog;
  private final UserService userService;
  private final Clock clock;
  private final Duration reviewTtl;

  public PlaceRecommendationService(
      SelectedStayFinder selectedStayFinder,
      StayGeocoder stayGeocoder,
      PlaceSearchService placeSearchService,
      PlaceRecommendationStore store,
      PlaceRecommendationLock lock,
      PlaceRateLimiter rateLimiter,
      PlaceReviewFinder reviewFinder,
      PlaceMapPhotoFinder mapPhotoFinder,
      CityCatalog cityCatalog,
      UserService userService,
      Clock clock,
      TrupassProperties properties) {
    this.selectedStayFinder = selectedStayFinder;
    this.stayGeocoder = stayGeocoder;
    this.placeSearchService = placeSearchService;
    this.store = store;
    this.lock = lock;
    this.rateLimiter = rateLimiter;
    this.reviewFinder = reviewFinder;
    this.mapPhotoFinder = mapPhotoFinder;
    this.cityCatalog = cityCatalog;
    this.userService = userService;
    this.clock = clock;
    this.reviewTtl = properties.places().reviewTtl();
  }

  /**
   * 지금 고른 숙소 주변 장소를 찾아 저장한다.
   *
   * <ul>
   *   <li>남의 검색이거나 없는 검색이면 {@code SEARCH404_1}, 검색이 끝나지 않아 조합이 없으면 {@code COMBINATION404_1}.
   *   <li>장소 데이터가 없는 도시면 {@code PLACE422_1} · {@code PLACE404_1}.
   *   <li>같은 버전에 이미 만들고 있으면 {@code PLACE409_1}.
   *   <li>숙소 좌표가 없으면 호텔 이름으로 찾는다(Google Places, 키가 있을 때). 유료라서 위의 거절을 모두 지난 뒤에 부른다. 그래도 없으면 {@code
   *       PLACE422_2}.
   *   <li>하루 횟수를 넘으면 {@code PLACE429_1}. 위의 거절은 횟수에 세지 않는다.
   * </ul>
   */
  public PlaceResDTO.Recommendation recommend(
      Long userId, Long searchId, int versionNo, PlaceReqDTO.Recommend request) {
    SelectedStay found = selectedStayFinder.find(userId, searchId, versionNo);
    placeSearchService.checkCity(found.cityCode());
    PlaceRecommendationLock.Held held =
        lock.tryLock(found.searchVersionId())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.RECOMMENDATION_CONFLICT));
    SelectedStay stay;
    PlaceRecommendationStore.Loaded saved;
    try {
      stay =
          found.latitude() == null || found.longitude() == null ? stayGeocoder.fill(found) : found;
      if (stay.latitude() == null || stay.longitude() == null) {
        throw new GeneralException(PlaceErrorCode.STAY_LOCATION_MISSING);
      }
      rateLimiter.acquire(userId);
      String revision =
          request == null
                  || request.revisionRequest() == null
                  || request.revisionRequest().isBlank()
              ? null
              : request.revisionRequest().strip();
      // 앞서 보낸 수정 요청에 이어 붙인다. 실제로 쓰는 것은 최근 몇 개뿐이다(PlaceQuery가 고른다).
      List<String> revisions = new ArrayList<>(store.revisions(stay.searchVersionId()));
      if (revision != null) {
        revisions.add(revision);
      }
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
                  true,
                  travelerProfile(userId)));
      // 스냅샷에는 공급사가 준 좌표만 적는다(found). Google Places로 찾은 좌표는 이번 응답과 장소 검색에만 쓴다.
      saved = save(found, revision, result);
    } finally {
      lock.unlock(held);
    }
    // 사진이 없는 장소의 Google 사진은 잠금을 푼 뒤에 찾는다(잠금을 쥔 채 외부 호출 시간을 늘리지 않는다). 저장하지 않고 이번 응답에만 싣는다.
    return PlaceRecommendationMapper.toResponse(
        saved, stay, stay.latitude(), stay.longitude(), mapPhotoFinder.find(saved));
  }

  /**
   * 같은 버전에 동시에 저장해 번호가 겹치면(잠금을 못 건 Redis 장애 때) 한 번 더 시도하고, 또 겹치면 {@code PLACE409_1}. 번호 말고 다른 무결성
   * 오류는 그대로 던진다.
   */
  private PlaceRecommendationStore.Loaded save(
      SelectedStay stay, String revision, PlaceSearchService.Result result) {
    try {
      return saveOnce(stay, revision, result);
    } catch (DataIntegrityViolationException first) {
      if (!PlaceRecommendationStore.isNumberCollision(first)) {
        throw first;
      }
      log.info(
          "place recommendation number collided, retrying: version={}", stay.searchVersionId());
      try {
        return saveOnce(stay, revision, result);
      } catch (DataIntegrityViolationException second) {
        if (!PlaceRecommendationStore.isNumberCollision(second)) {
          throw second;
        }
        throw new GeneralException(PlaceErrorCode.RECOMMENDATION_CONFLICT, second);
      }
    }
  }

  private PlaceRecommendationStore.Loaded saveOnce(
      SelectedStay stay, String revision, PlaceSearchService.Result result) {
    Instant now = clock.instant();
    return store.save(stay, revision, result, now, reviewsExpireAt(now, result.reviewFailures()));
  }

  /**
   * 가장 최근 추천. 아직 없으면 {@code PLACE404_2}. 그 뒤 조합의 숙소를 바꿨으면 {@code hotel.current}가 false다.
   *
   * <p>후기를 다시 찾을 시각이 지났으면 차례를 잡은 요청 하나만 지우고 다시 찾는다(후기 검색 결과를 오래 두지 않는다). 차례를 못 잡은 요청은 저장된 후기를 그대로
   * 보여 준다.
   */
  public PlaceResDTO.Recommendation latest(Long userId, Long searchId, int versionNo) {
    SelectedStay stay = selectedStayFinder.find(userId, searchId, versionNo);
    PlaceRecommendationStore.Loaded loaded =
        store
            .latest(stay.searchVersionId())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.RECOMMENDATION_NOT_FOUND));
    Instant now = clock.instant();
    PlaceRecommendation recommendation = loaded.recommendation();
    if (!recommendation.getReviewsExpireAt().isAfter(now)
        && store.claimReviewRefresh(recommendation.getId(), now, now.plus(REVIEW_REFRESH_CLAIM))) {
      loaded = refreshReviews(loaded);
    }
    return toResponse(loaded, stay);
  }

  /**
   * 그 숙소로 받아 둔 추천 장소 수. 추천을 받지 않았거나 가장 최근 추천이 다른 숙소로 받은 것이면 0이다. 저장한 것만 세고 후기를 다시 찾지 않는다.
   *
   * <p>누구의 검색인지는 보지 않는다. 부르는 쪽(내 여행)이 자기 주문에서 꺼낸 번호만 넘긴다.
   */
  public int countForStay(Long searchVersionId, Long stayOfferId) {
    return store.countForStay(searchVersionId, stayOfferId);
  }

  /** 저장한 숙소 좌표가 없으면(Google Places로 찾았던 숙소) 같은 위치 검색 캐시에서 채운다. 그래도 없으면 {@code null}로 준다. */
  private PlaceResDTO.Recommendation toResponse(
      PlaceRecommendationStore.Loaded loaded, SelectedStay currentStay) {
    PlaceRecommendation r = loaded.recommendation();
    Double latitude = r.getLatitude();
    Double longitude = r.getLongitude();
    if (latitude == null || longitude == null) {
      Optional<SearchClientResDTO.StayLocation> located =
          stayGeocoder.locate(r.getStayOfferId(), r.getHotelName(), r.getCityCode());
      latitude = located.map(SearchClientResDTO.StayLocation::latitude).orElse(null);
      longitude = located.map(SearchClientResDTO.StayLocation::longitude).orElse(null);
    }
    return PlaceRecommendationMapper.toResponse(
        loaded, currentStay, latitude, longitude, mapPhotoFinder.find(loaded));
  }

  /** 다시 찾을 시각: 모두 찾았으면 {@code review-ttl} 뒤, 실패한 장소가 있으면 {@link #REVIEW_RETRY_AFTER} 뒤(더 짧은 쪽). */
  private Instant reviewsExpireAt(Instant now, int failures) {
    Duration wait =
        failures > 0 && REVIEW_RETRY_AFTER.compareTo(reviewTtl) < 0
            ? REVIEW_RETRY_AFTER
            : reviewTtl;
    return now.plus(wait);
  }

  /** 후기를 다시 찾는다. 실패한 장소는 후기 없이 두고(오래된 후기를 남기지 않는다) 조금 뒤 다시 찾는다. */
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
    Instant now = clock.instant();
    Instant expireAt = reviewsExpireAt(now, found.failed());
    Map<Long, List<PlaceRecommendationReview>> reviews =
        store.replaceReviews(
            recommendation.getId(), found.reviews(), found.photos(), found.failed(), now, expireAt);
    // 응답에 새 실패 수와 사진이 보이게 읽어 둔 객체도 맞춘다(저장은 replaceReviews가 했다).
    recommendation.reviewsFetched(now, found.failed(), expireAt);
    for (PlaceRecommendationItem item : loaded.items()) {
      Optional<PlaceClientResDTO.PlaceImage> photo = found.photos().get(item.getId());
      if (photo != null) {
        PlaceRecommendationStore.changePhoto(item, photo.orElse(null));
      }
    }
    return new PlaceRecommendationStore.Loaded(
        recommendation, loaded.groups(), loaded.items(), loaded.sources(), reviews);
  }

  /** AI 장소 선정에 실을 회원 성향. 회원 정보 입력 전이면 {@code null}이다. 읽지 못하면(탈퇴 등) 성향 없이 고른다. 관심사는 화면 문구로 넘긴다. */
  private PlaceClientReqDTO.TravelerProfile travelerProfile(Long userId) {
    UserResDTO.TravelPreference preference;
    try {
      preference = userService.getTravelPreference(userId);
    } catch (GeneralException e) {
      log.info("place traveler profile skipped: code={}", e.getErrorCode().getCode());
      return null;
    }
    return toTravelerProfile(preference);
  }

  static PlaceClientReqDTO.TravelerProfile toTravelerProfile(
      UserResDTO.TravelPreference preference) {
    if (preference == null) {
      return null;
    }
    List<String> interests =
        preference.interests() == null
            ? List.of()
            : preference.interests().stream().map(TravelInterest::getLabel).toList();
    if (preference.ageGroup() == null && interests.isEmpty()) {
      return null;
    }
    return new PlaceClientReqDTO.TravelerProfile(preference.ageGroup(), interests);
  }
}
