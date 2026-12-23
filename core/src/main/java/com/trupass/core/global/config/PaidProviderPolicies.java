package com.trupass.core.global.config;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * 유료 공급사(Ignav, SerpApi, Google Places)의 캐시 유효기간과 한도. {@link ClientConfig}가 client를 감쌀 때와 지난 캐시 행을
 * 지우는 주기 작업이 같은 값을 쓴다. 추천 장소 사진(Google Places)의 장소 ID 캐시와 사진 주소 한도도 여기에 둔다.
 */
public final class PaidProviderPolicies {
  private static final String GOOGLE_PLACES = "google_places";
  private static final String GOOGLE_PLACE_IDS = "google_place_ids";
  private static final String GOOGLE_PLACE_PHOTOS = "google_place_photos";
  private static final String GOOGLE_PLACE_RATINGS = "google_place_ratings";
  private static final String GOOGLE_WALK_ROUTES = "google_walk_routes";
  private static final Duration UNUSED_CACHE_TTL = Duration.ofDays(1);

  /** 정리 작업이 다음 실행 전에 만료될 행까지 미리 지우는 공급사. Google 약관상 좌표를 30일 넘겨 두면 안 된다. 나머지 공급사는 이미 만료된 행만 지운다. */
  public static final Set<String> PURGE_AHEAD = Set.of(GOOGLE_PLACES);

  private PaidProviderPolicies() {}

  static Policy ignav(TrupassProperties.Ignav ignav) {
    return new Policy(
        "ignav",
        ignav.cacheTtl(),
        ignav.totalLimit(),
        Integer.MAX_VALUE,
        ignav.dailyLimit(),
        Integer.MAX_VALUE);
  }

  static Policy serpApi(TrupassProperties.SerpApi serp) {
    return new Policy(
        "serpapi",
        serp.cacheTtl(),
        Integer.MAX_VALUE,
        serp.monthlyLimit(),
        serp.dailyLimit(),
        serp.hourlyLimit());
  }

  static Policy googlePlaces(TrupassProperties.GooglePlaces places) {
    return new Policy(
        GOOGLE_PLACES,
        places.cacheTtl(),
        Integer.MAX_VALUE,
        places.monthlyLimit(),
        Integer.MAX_VALUE,
        Integer.MAX_VALUE);
  }

  /**
   * 추천 장소의 Google 장소 ID 캐시. ID만 받는 무료 호출이라 한도를 두지 않는다. 장소 ID는 약관상 오래 저장해도 되어 {@link #PURGE_AHEAD}에
   * 넣지 않는다.
   */
  static Policy googlePlaceIds(TrupassProperties.GooglePhoto photo) {
    return new Policy(
        GOOGLE_PLACE_IDS,
        photo.idTtl(),
        Integer.MAX_VALUE,
        Integer.MAX_VALUE,
        Integer.MAX_VALUE,
        Integer.MAX_VALUE);
  }

  /**
   * 추천 장소의 Google 사진 주소(유료) 월 · 일 한도. 사진 주소는 약관상 저장하지 않아 응답 캐시 행이 없다. 그래서 {@link #all}에 넣지
   * 않는다(유효기간은 쓰이지 않는 값이다). 일 한도가 0 이하면 두지 않는다.
   */
  static Policy googlePlacePhotos(TrupassProperties.GooglePhoto photo) {
    return new Policy(
        GOOGLE_PLACE_PHOTOS,
        UNUSED_CACHE_TTL,
        Integer.MAX_VALUE,
        photo.monthlyLimit(),
        photo.dailyLimit() > 0 ? photo.dailyLimit() : Integer.MAX_VALUE,
        Integer.MAX_VALUE);
  }

  /** 추천 장소의 Google 평점 월 · 일 한도. 약관상 저장하지 않아 {@link #all}에 넣지 않는다. */
  static Policy googlePlaceRatings(TrupassProperties.GoogleMapInfo info) {
    return callLimit(GOOGLE_PLACE_RATINGS, info.ratingMonthlyLimit(), info.ratingDailyLimit());
  }

  /** 추천 장소까지의 Google 도보 경로 월 · 일 한도(요청 수). 약관상 저장하지 않아 {@link #all}에 넣지 않는다. */
  static Policy googleWalkRoutes(TrupassProperties.GoogleMapInfo info) {
    return callLimit(GOOGLE_WALK_ROUTES, info.walkMonthlyLimit(), info.walkDailyLimit());
  }

  private static Policy callLimit(String provider, int monthlyLimit, int dailyLimit) {
    return new Policy(
        provider, UNUSED_CACHE_TTL, Integer.MAX_VALUE, monthlyLimit, dailyLimit, Integer.MAX_VALUE);
  }

  /** 응답을 저장하는 모든 유료 공급사. 꺼 둔 공급사도 넣는다(끄기 전에 저장한 행도 유효기간 뒤에 지워야 한다). */
  public static List<Policy> all(TrupassProperties properties) {
    TrupassProperties.Search search = properties.search();
    return List.of(
        ignav(search.ignav()),
        serpApi(search.serpapi()),
        googlePlaces(search.googlePlaces()),
        googlePlaceIds(properties.places().googlePhoto()));
  }
}
