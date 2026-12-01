package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 좌표가 없는 숙소(SerpApi 등)의 위치를 호텔 이름으로 찾아 이번 응답에만 채운다.
 *
 * <ul>
 *   <li>찾은 좌표는 숙소 행({@code search_stay_offers})에 적지 않는다. Google 약관상 좌표는 30일까지만 잠시 저장할 수 있어서, 유료
 *       캐시({@code search_provider_responses}, {@code cache-ttl})에만 두고 요청마다 거기서 다시 꺼낸다(캐시를 맞히면 한도를
 *       쓰지 않는다). 주소·이름은 쓰지 않고 공급사가 준 주소를 그대로 둔다. 장소 추천 스냅샷({@code place_recommendations})에도 적지 않고,
 *       추천을 응답할 때 {@link #locate}로 다시 채운다.
 *   <li>트랜잭션을 열지 않는다(외부 호출, 규칙 6).
 *   <li>찾지 못하거나 실패해도 예외를 던지지 않고 원래 값을 돌려준다. 못 찾은 숙소는 서버 메모리에 {@code miss-ttl} 동안 기억해서 캐시도 다시 보지
 *       않는다. 유료 캐시는 빈 결과와 아래 거리 검사 전의 좌표도 저장하므로, {@code miss-ttl}이 지나도 {@code cache-ttl}(30일) 안에는
 *       같은 검색어로 Google을 다시 부르지 않고 같은 결과를 받는다(월 한도를 지키려고 일부러 그렇게 둔다). 시간 초과·서버 오류처럼 잠깐의 실패와 저장소
 *       실패·한도 초과로 부르지 못한 경우는 {@link #FAILURE_TTL} 동안만 기억한다.
 *   <li>찾은 곳이 목적지 도심에서 {@link #MAX_DISTANCE_METERS}보다 멀면 다른 곳으로 보고 버린다.
 *   <li>키가 없거나 목적지가 지원 도시가 아니면 아무것도 하지 않는다.
 * </ul>
 */
@Component
public class StayGeocoder {
  /** 못 찾은 숙소를 이만큼 넘게 기억하면 비운다. */
  static final int MAX_MISSES = 10_000;

  /** 시간 초과·서버 오류처럼 잠깐의 실패를 기억하는 시간. 못 찾은 경우보다 짧게 둔다. */
  static final Duration FAILURE_TTL = Duration.ofMinutes(1);

  /** 목적지 도심에서 이 거리 안이어야 그 도시의 숙소로 본다(나리타 공항 근처 숙소도 들어오는 거리). */
  static final double MAX_DISTANCE_METERS = 60_000;

  private static final double EARTH_RADIUS_METERS = 6_371_000;

  private static final Logger log = LoggerFactory.getLogger(StayGeocoder.class);

  private final StayGeocodeClient client;
  private final CityCatalog cityCatalog;
  private final Clock clock;
  private final Duration missTtl;
  private final ConcurrentHashMap<Long, Instant> misses = new ConcurrentHashMap<>();

  public StayGeocoder(
      StayGeocodeClient client,
      CityCatalog cityCatalog,
      Clock clock,
      TrupassProperties properties) {
    this.client = client;
    this.cityCatalog = cityCatalog;
    this.clock = clock;
    this.missTtl = properties.search().googlePlaces().missTtl();
  }

  /** 고른 숙소에 좌표가 없으면 찾아 채운다(주소는 그대로). 못 찾으면 그대로 돌려준다. */
  public SelectedStay fill(SelectedStay stay) {
    if (stay == null || (stay.latitude() != null && stay.longitude() != null)) {
      return stay;
    }
    return locate(stay.stayOfferId(), stay.hotelName(), stay.cityCode())
        .map(found ->
            new SelectedStay(
                stay.searchId(),
                stay.versionNo(),
                stay.searchVersionId(),
                stay.cityCode(),
                stay.experienceSentence(),
                stay.stayOfferId(),
                stay.hotelName(),
                found.latitude(),
                found.longitude(),
                stay.address()))
        .orElse(stay);
  }

  /** 조합의 숙소에 좌표가 없으면 찾아 채운다(주소는 그대로). 못 찾으면 그대로 돌려준다. */
  public SearchResDTO.Combination fill(SearchResDTO.Combination combination, String cityCode) {
    if (combination == null || combination.stay() == null || combination.stay().located()) {
      return combination;
    }
    SearchResDTO.CombinationStay stay = combination.stay();
    return locate(stay.stayOfferId(), stay.hotelName(), cityCode)
        .map(found -> combination.withStay(stay.withLocation(found.latitude(), found.longitude())))
        .orElse(combination);
  }

  /**
   * 호텔 이름과 도시 영문명으로 위치를 찾는다(저장하지 않는다). 키가 없거나, 최근에 못 찾은 숙소거나, 실패하거나, 찾은 곳이 목적지에서 멀면 빈 값이다.
   *
   * @param cityCode 목적지 도시 코드. 모르는 도시면 찾은 곳이 맞는지 볼 수 없어서 찾지 않는다.
   */
  public Optional<SearchClientResDTO.StayLocation> locate(
      Long stayOfferId, String hotelName, String cityCode) {
    if (stayOfferId == null || hotelName == null || hotelName.isBlank() || !client.enabled()) {
      return Optional.empty();
    }
    Optional<CityCatalog.City> city = cityCatalog.byCode(cityCode);
    if (city.isEmpty()) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    Instant missedUntil = misses.get(stayOfferId);
    if (missedUntil != null) {
      if (now.isBefore(missedUntil)) {
        return Optional.empty();
      }
      misses.remove(stayOfferId, missedUntil);
    }
    Optional<SearchClientResDTO.StayLocation> found;
    try {
      found = client.geocode(query(hotelName, cityCode), city.get().countryCode());
    } catch (RuntimeException e) {
      log.warn(
          "stay geocode failed: stayOfferId={} ({})", stayOfferId, e.getClass().getSimpleName());
      remember(stayOfferId, now.plus(FAILURE_TTL));
      return Optional.empty();
    }
    if (found.isEmpty()) {
      log.info("stay geocode found nothing: stayOfferId={}", stayOfferId);
      remember(stayOfferId, now.plus(missTtl));
      return Optional.empty();
    }
    SearchClientResDTO.StayLocation location = found.get();
    if (!near(city.get(), location.latitude(), location.longitude())) {
      log.info("stay geocode too far from {}: stayOfferId={}", city.get().code(), stayOfferId);
      remember(stayOfferId, now.plus(missTtl));
      return Optional.empty();
    }
    return Optional.of(location);
  }

  /** 검색어: 호텔 이름 + 도시 영문명(예: {@code Hotel Gracery Shinjuku Tokyo}). */
  String query(String hotelName, String cityCode) {
    String city = cityCatalog.byCode(cityCode).map(CityCatalog.City::nameEn).orElse("");
    String name = hotelName.strip();
    if (city.isEmpty() || name.toLowerCase(Locale.ROOT).contains(city.toLowerCase(Locale.ROOT))) {
      return name;
    }
    return name + " " + city;
  }

  private void remember(Long stayOfferId, Instant until) {
    if (misses.size() >= MAX_MISSES) {
      misses.clear();
    }
    misses.put(stayOfferId, until);
  }

  /** 찾은 곳이 목적지 도심에서 {@link #MAX_DISTANCE_METERS} 안인지. */
  static boolean near(CityCatalog.City city, double latitude, double longitude) {
    return meters(city.latitude(), city.longitude(), latitude, longitude) <= MAX_DISTANCE_METERS;
  }

  /** 두 점 사이의 직선거리(미터, haversine). */
  static double meters(double lat1, double lon1, double lat2, double lon2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLon = Math.toRadians(lon2 - lon1);
    double h =
        Math.pow(Math.sin(dLat / 2), 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.pow(Math.sin(dLon / 2), 2);
    return 2 * EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(h)));
  }
}
