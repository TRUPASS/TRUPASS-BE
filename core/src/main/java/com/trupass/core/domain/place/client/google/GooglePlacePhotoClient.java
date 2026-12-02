package com.trupass.core.domain.place.client.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Google Places API(New)로 장소 사진을 찾는다. 이미지 검색으로 사진을 못 찾은 추천 장소에만 쓴다.
 *
 * <ul>
 *   <li>{@link #placeId}: {@code POST /v1/places:searchText}. 필드 마스크가 {@code places.id}뿐이라 무료다(Text
 *       Search Essentials IDs Only). <b>다른 필드를 더하면 유료가 된다.</b> 장소 좌표 주변 약 500m 사각형 안에서만 찾는다.
 *       Google에 그 장소가 없을 때 근처의 다른 장소가 잡혀 엉뚱한 사진이 나오는 일을 줄인다.
 *   <li>{@link #firstPhoto}: {@code GET /v1/places/{id}}. 필드 마스크 {@code id,photos}, 무료다(Place
 *       Details Essentials IDs Only). 첫 번째 사진만 쓴다.
 *   <li>{@link #photoUri}: {@code GET /v1/{사진 이름}/media}. <b>유료다</b>(Place Details Photos). 리다이렉트
 *       대신 주소를 JSON으로 받는다({@code skipHttpRedirect}). 받은 주소에는 키가 없다.
 *   <li>키는 헤더({@code X-Goog-Api-Key})에 싣는다. 예외에 원인을 싣지 않고 키를 남기지 않는다.
 *   <li>401·403·429를 받으면 세 호출 모두 한 시간 동안 부르지 않는다. 키가 틀렸거나 한도를 다 쓴 경우라서 다시 불러도 같다.
 *   <li>사진 정보 호출의 404는 그 장소 ID가 없어진 것이라 사진이 없는 것으로 본다. 그 밖의 오류는 실패다.
 *   <li>200인데 본문이 비었거나 읽을 수 없으면 실패({@code PLACE502_4})다. 못 찾은 결과로 보면 캐시에 오래 남기 때문이다.
 *   <li>응답에서 온 장소 ID · 사진 이름 · 주소는 모양을 검사한 뒤에만 쓴다(경로에 넣거나 화면에 내보내는 값이다).
 * </ul>
 */
public final class GooglePlacePhotoClient implements PlaceMapPhotoClient {
  static final String SEARCH_PATH = "/v1/places:searchText";
  static final String SEARCH_FIELD_MASK = "places.id";
  static final String DETAILS_FIELD_MASK = "id,photos";
  static final Duration BLOCK_AFTER_DENIED = Duration.ofHours(1);

  /** 사각형의 위도 반폭(약 500m). 경도 반폭은 위도에 맞춰 넓힌다. */
  static final double HALF_SIDE_DEGREES = 0.0045;

  static final int MAX_AUTHOR = 100;
  static final int MAX_WIDTH_PX = 4800;

  private static final int MAX_QUERY = 200;
  private static final int MAX_PHOTO_NAME = 1024;
  private static final int MAX_URL = 2048;
  private static final Pattern PLACE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,512}$");
  private static final Pattern PHOTO_NAME =
      Pattern.compile("^places/[A-Za-z0-9_-]+/photos/[A-Za-z0-9_-]+$");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(GooglePlacePhotoClient.class);

  private final RestClient restClient;
  private final String apiKey;
  private final Clock clock;

  /** 401·403·429를 받은 뒤 다시 부를 수 있는 시각. null이면 막지 않는다. */
  private volatile Instant blockedUntil;

  /**
   * @param apiKey Places API 키. 비어 있으면 {@link #enabled()}가 false이고 부르지 않는다.
   */
  public GooglePlacePhotoClient(RestClient restClient, String apiKey, Clock clock) {
    this.restClient = restClient;
    this.apiKey = apiKey == null ? "" : apiKey.strip();
    this.clock = clock;
  }

  @Override
  public boolean enabled() {
    return !apiKey.isEmpty();
  }

  /** 401·403·429를 받은 뒤 한 시간 동안은 false다. 그동안은 한도를 쓰지 않는다. */
  public boolean available() {
    Instant until = blockedUntil;
    return until == null || !clock.instant().isBefore(until);
  }

  @Override
  public Optional<String> placeId(String name, double latitude, double longitude) {
    checkEnabled();
    Optional<Map<String, Object>> request = searchBody(name, latitude, longitude);
    if (request.isEmpty()) {
      return Optional.empty();
    }
    SearchResponse response =
        call(
            "search",
            SearchResponse.class,
            () ->
                restClient
                    .post()
                    .uri(SEARCH_PATH)
                    .header("X-Goog-Api-Key", apiKey)
                    .header("X-Goog-FieldMask", SEARCH_FIELD_MASK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request.get())
                    .retrieve()
                    .body(byte[].class));
    if (response.places() == null || response.places().isEmpty()) {
      return Optional.empty();
    }
    Place place = response.places().getFirst();
    return place == null || !validPlaceId(place.id()) ? Optional.empty() : Optional.of(place.id());
  }

  @Override
  public Optional<PlaceClientResDTO.MapPhotoRef> firstPhoto(String placeId) {
    checkEnabled();
    if (!validPlaceId(placeId)) {
      return Optional.empty();
    }
    DetailsResponse response;
    try {
      response = details(placeId);
    } catch (PlaceGone e) {
      // 저장해 둔 장소 ID가 없어진 경우다. 사진이 없는 것으로 본다(실패로 보면 1분마다 다시 부른다).
      return Optional.empty();
    }
    if (response.photos() == null || response.photos().isEmpty()) {
      return Optional.empty();
    }
    Photo photo = response.photos().getFirst();
    if (photo == null || !validPhotoName(photo.name())) {
      return Optional.empty();
    }
    return Optional.of(
        new PlaceClientResDTO.MapPhotoRef(
            photo.name(), mapsUrl(photo.googleMapsUri()), author(photo.authorAttributions())));
  }

  private DetailsResponse details(String placeId) {
    return call(
        "details",
        DetailsResponse.class,
        () ->
            restClient
                .get()
                .uri("/v1/places/{placeId}", placeId)
                .header("X-Goog-Api-Key", apiKey)
                .header("X-Goog-FieldMask", DETAILS_FIELD_MASK)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(byte[].class));
  }

  @Override
  public Optional<String> photoUri(String photoName, int maxWidthPx) {
    checkEnabled();
    if (!validPhotoName(photoName)) {
      return Optional.empty();
    }
    int width = Math.clamp(maxWidthPx, 1, MAX_WIDTH_PX);
    MediaResponse response =
        call(
            "photo",
            MediaResponse.class,
            () ->
                restClient
                    .get()
                    // 사진 이름은 위에서 모양을 검사했으므로 경로에 그대로 붙인다(슬래시가 들어 있어 변수로는 넣지 못한다).
                    .uri(uri ->
                        uri.path("/v1/" + photoName + "/media")
                            .queryParam("maxWidthPx", width)
                            .queryParam("skipHttpRedirect", true)
                            .build())
                    .header("X-Goog-Api-Key", apiKey)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(byte[].class));
    return Optional.ofNullable(photoUrl(response.photoUri()));
  }

  private void checkEnabled() {
    if (!enabled()) {
      throw new GeneralException(PlaceErrorCode.SEARCH_NOT_CONFIGURED);
    }
  }

  /** 세 호출이 같이 쓰는 호출 · 오류 처리 · 본문 읽기. 막힌 동안은 부르지 않고 바로 실패다. */
  private <T> T call(String step, Class<T> type, Supplier<byte[]> request) {
    if (!available()) {
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    byte[] body;
    try {
      body = request.get();
    } catch (RestClientResponseException e) {
      int status = e.getStatusCode().value();
      if (status == 401 || status == 403 || status == 429) {
        Instant until = clock.instant().plus(BLOCK_AFTER_DENIED);
        blockedUntil = until;
        log.warn("google place photo {} denied: status={}; blocked until {}", step, status, until);
      } else if (status == 404 && "details".equals(step)) {
        throw new PlaceGone();
      } else {
        log.warn("google place photo {} failed: status={}", step, status);
      }
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    } catch (RestClientException e) {
      boolean timeout = PlaceClientErrors.isTimeout(e);
      log.warn(
          "google place photo {} {}: {}",
          step,
          timeout ? "timed out" : "failed",
          e.getClass().getSimpleName());
      throw new GeneralException(
          timeout ? PlaceErrorCode.SEARCH_TIMEOUT : PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    if (body == null || body.length == 0) {
      log.warn("google place photo {} response empty", step);
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    T response;
    try {
      response = JSON.readValue(body, type);
    } catch (JacksonException e) {
      response = null;
    }
    if (response == null) {
      log.warn("google place photo {} response unreadable", step);
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    return response;
  }

  /**
   * 장소 ID 검색 본문. 찾을 수 없는 입력이면 빈 값이다(부르지 않는다): 이름이 비었거나, 좌표가 유한하지 않거나 범위를 벗어났거나 (0,0)이거나, 사각형이 경도
   * ±180을 넘는 경우.
   */
  static Optional<Map<String, Object>> searchBody(String name, double latitude, double longitude) {
    if (name == null
        || name.isBlank()
        || !Double.isFinite(latitude)
        || !Double.isFinite(longitude)
        || Math.abs(latitude) > 90
        || Math.abs(longitude) > 180
        || (latitude == 0 && longitude == 0)) {
      return Optional.empty();
    }
    // 경도 1도의 길이는 위도가 높을수록 줄어든다. 극지방에서 한없이 커지지 않게 아래를 막는다.
    double halfLng = HALF_SIDE_DEGREES / Math.max(Math.cos(Math.toRadians(latitude)), 0.2);
    double west = longitude - halfLng;
    double east = longitude + halfLng;
    if (west < -180 || east > 180) {
      return Optional.empty();
    }
    String text = name.strip();
    if (text.length() > MAX_QUERY) {
      text = text.substring(0, MAX_QUERY);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("textQuery", text);
    body.put("pageSize", 1);
    body.put(
        "locationRestriction",
        Map.of(
            "rectangle",
            Map.of(
                "low", point(Math.max(latitude - HALF_SIDE_DEGREES, -90), west),
                "high", point(Math.min(latitude + HALF_SIDE_DEGREES, 90), east))));
    return Optional.of(body);
  }

  private static Map<String, Object> point(double latitude, double longitude) {
    Map<String, Object> point = new LinkedHashMap<>();
    point.put("latitude", latitude);
    point.put("longitude", longitude);
    return point;
  }

  static boolean validPlaceId(String placeId) {
    return placeId != null && PLACE_ID.matcher(placeId).matches();
  }

  static boolean validPhotoName(String name) {
    return name != null && name.length() <= MAX_PHOTO_NAME && PHOTO_NAME.matcher(name).matches();
  }

  /** 사진 주소. https이고 호스트가 {@code googleusercontent.com}으로 끝날 때만 쓴다. 아니면 {@code null}. */
  static String photoUrl(String url) {
    String host = httpsHost(url);
    return host != null
            && (host.equals("googleusercontent.com") || host.endsWith(".googleusercontent.com"))
        ? url.strip()
        : null;
  }

  /** Google Maps의 사진 주소. https이고 호스트가 {@code google.com}이거나 그 하위일 때만 쓴다. 아니면 {@code null}. */
  static String mapsUrl(String url) {
    String host = httpsHost(url);
    return host != null && (host.equals("google.com") || host.endsWith(".google.com"))
        ? url.strip()
        : null;
  }

  /** https 주소의 호스트(소문자). 너무 길거나 https가 아니거나 잘못된 주소면 {@code null}. */
  private static String httpsHost(String url) {
    if (url == null || url.isBlank() || url.strip().length() > MAX_URL) {
      return null;
    }
    try {
      URI uri = URI.create(url.strip());
      if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
        return null;
      }
      return uri.getHost().toLowerCase(Locale.ROOT);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** 첫 번째 올린 사람의 이름({@value #MAX_AUTHOR}자까지). 없으면 {@code null}. */
  static String author(List<Attribution> attributions) {
    if (attributions == null || attributions.isEmpty() || attributions.getFirst() == null) {
      return null;
    }
    String name = attributions.getFirst().displayName();
    if (name == null || name.isBlank()) {
      return null;
    }
    String text = name.strip();
    return text.length() > MAX_AUTHOR ? text.substring(0, MAX_AUTHOR).strip() : text;
  }

  /** 사진 정보 호출이 404를 받았다(그 장소 ID가 이제 없다). 이 클래스 안에서만 쓰고 밖으로 던지지 않는다. */
  private static final class PlaceGone extends RuntimeException {
    PlaceGone() {
      super(null, null, false, false);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record SearchResponse(List<Place> places) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Place(String id) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record DetailsResponse(List<Photo> photos) {}

  /** 쓰지 않는 칸(widthPx, heightPx, flagContentUri)은 읽지 않는다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Photo(String name, List<Attribution> authorAttributions, String googleMapsUri) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Attribution(String displayName) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record MediaResponse(String photoUri) {}
}
