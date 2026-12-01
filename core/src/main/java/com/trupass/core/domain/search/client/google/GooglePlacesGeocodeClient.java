package com.trupass.core.domain.search.client.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Google Places API(New) Text Search로 숙소 위치를 찾는다(유료).
 *
 * <ul>
 *   <li>{@code POST /v1/places:searchText}에 검색어 하나를 보내고 첫 결과만 쓴다. 필드 마스크로 좌표·주소·이름만 받아서 가장 싼
 *       등급(Text Search Pro)으로 센다.
 *   <li>숙소({@code lodging})만 받고, 목적지 나라 코드를 {@code regionCode}로 보낸다. 이름이 흔한 호텔이 다른 장소나 다른 나라 호텔로
 *       잡히는 일을 줄인다.
 *   <li>키는 헤더({@code X-Goog-Api-Key})에 싣는다. 예외에 원인을 싣지 않고 키를 남기지 않는다.
 *   <li>401·403·429를 받으면 한 시간 동안 부르지 않는다. 키가 틀렸거나 한도를 다 쓴 경우라서 다시 불러도 같다.
 * </ul>
 */
public final class GooglePlacesGeocodeClient implements StayGeocodeClient {
  static final String PATH = "/v1/places:searchText";
  static final String FIELD_MASK = "places.location,places.formattedAddress,places.displayName";
  static final Duration BLOCK_AFTER_DENIED = Duration.ofHours(1);
  static final String INCLUDED_TYPE = "lodging";

  private static final int MAX_QUERY = 200;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(GooglePlacesGeocodeClient.class);

  private final RestClient restClient;
  private final String apiKey;
  private final Clock clock;

  /** 401·403·429를 받은 뒤 다시 부를 수 있는 시각. null이면 막지 않는다. */
  private volatile Instant blockedUntil;

  /**
   * @param apiKey Places API 키. 비어 있으면 {@link #enabled()}가 false이고 부르지 않는다.
   */
  public GooglePlacesGeocodeClient(RestClient restClient, String apiKey, Clock clock) {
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
  public Optional<SearchClientResDTO.StayLocation> geocode(String query, String regionCode) {
    if (!enabled()) {
      throw new GeneralException(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    }
    if (query == null || query.isBlank()) {
      return Optional.empty();
    }
    if (!available()) {
      throw new GeneralException(SearchErrorCode.SEARCH_BUSY);
    }
    String text = query.strip();
    if (text.length() > MAX_QUERY) {
      text = text.substring(0, MAX_QUERY);
    }
    byte[] body;
    try {
      body =
          restClient
              .post()
              .uri(PATH)
              .header("X-Goog-Api-Key", apiKey)
              .header("X-Goog-FieldMask", FIELD_MASK)
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON)
              .body(requestBody(text, regionCode))
              .retrieve()
              .body(byte[].class);
    } catch (RestClientResponseException e) {
      int status = e.getStatusCode().value();
      if (status == 401 || status == 403 || status == 429) {
        Instant until = clock.instant().plus(BLOCK_AFTER_DENIED);
        blockedUntil = until;
        log.warn("google places denied: status={}; blocked until {}", status, until);
        throw new GeneralException(SearchErrorCode.SEARCH_BUSY);
      }
      log.warn("google places search failed: status={}", status);
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    } catch (ResourceAccessException e) {
      log.warn("google places search timed out: {}", e.getClass().getSimpleName());
      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT);
    } catch (RestClientException e) {
      log.warn("google places search failed: {}", e.getClass().getSimpleName());
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    }
    Response response;
    try {
      response = body == null || body.length == 0 ? null : JSON.readValue(body, Response.class);
    } catch (JacksonException e) {
      log.warn("google places response unreadable");
      return Optional.empty();
    }
    return response == null ? Optional.empty() : first(response);
  }

  /** 요청 본문. 숙소만 받고, 나라 코드를 알면 함께 보낸다. */
  static Map<String, Object> requestBody(String text, String regionCode) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("textQuery", text);
    body.put("languageCode", "ko");
    body.put("maxResultCount", 1);
    body.put("includedType", INCLUDED_TYPE);
    body.put("strictTypeFiltering", true);
    if (regionCode != null && !regionCode.isBlank()) {
      body.put("regionCode", regionCode.strip().toUpperCase(Locale.ROOT));
    }
    return body;
  }

  /** 첫 결과의 좌표가 올바른 범위일 때만 쓴다. */
  static Optional<SearchClientResDTO.StayLocation> first(Response response) {
    if (response.places() == null || response.places().isEmpty()) {
      return Optional.empty();
    }
    Place place = response.places().getFirst();
    if (place == null || place.location() == null) {
      return Optional.empty();
    }
    Double lat = place.location().latitude();
    Double lon = place.location().longitude();
    if (lat == null
        || lon == null
        || !Double.isFinite(lat)
        || !Double.isFinite(lon)
        || Math.abs(lat) > 90
        || Math.abs(lon) > 180
        || (lat == 0 && lon == 0)) {
      return Optional.empty();
    }
    String address = blankToNull(place.formattedAddress());
    String name = place.displayName() == null ? null : blankToNull(place.displayName().text());
    return Optional.of(new SearchClientResDTO.StayLocation(lat, lon, address, name));
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Response(List<Place> places) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Place(Location location, String formattedAddress, DisplayName displayName) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Location(Double latitude, Double longitude) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record DisplayName(String text) {}
}
