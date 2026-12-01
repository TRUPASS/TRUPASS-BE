package com.trupass.core.domain.search.client.serpapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * SerpApi Google Hotels 검색(유료). 키가 쿼리 문자열에 실리므로 예외에 원인을 싣지 않고 주소·메시지를 남기지 않는다.
 *
 * <ul>
 *   <li>{@code GET /search.json?engine=google_hotels}에 원화({@code currency=KRW})·한국({@code gl=kr},
 *       {@code hl=ko})으로 묻는다. 값은 모두 URI 변수로 넘겨 한 번만 인코딩한다({@code + / =} → {@code %2B %2F %3D}).
 *   <li>가격은 세금·수수료를 포함한 숙박 전체 금액이다. {@code total_rate.extracted_after_taxes_fees}가 있으면 그 값, 없으면
 *       {@code total_rate.extracted_lowest}다. 원 단위 아래는 반올림한다. {@code gl=kr}·원화 응답에는 세전·세후 금액이 따로 오지
 *       않고 최저가만 온다. 2026-12 실제 호출에서 같은 숙소의 {@code gl=us} 세후 금액과 같거나 몇 % 안에서 맞아서 세금 포함 금액으로 본다.
 *   <li>광고({@code ads[]})와 스폰서 숙소는 쓰지 않는다. 환불 여부·주소·객실은 응답에 없어서 모르는 값(null)으로 둔다.
 *   <li>검색 횟수를 다 써서 429를 받으면 한 시간 동안 부르지 않는다. 다른 오류는 막지 않는다.
 * </ul>
 */
public final class SerpApiStaySearchClient implements StaySearchClient {
  public static final String SOURCE = "SERPAPI_GOOGLE_HOTELS";
  static final Duration BLOCK_AFTER_429 = Duration.ofHours(1);

  private static final String HOTEL_ID_PREFIX = "GH-";

  /** 저장 칸(hotel_id VARCHAR(64))에 들어가는 최대 길이. 넘으면 토큰을 해시로 줄인다. */
  private static final int MAX_HOTEL_ID = 64;

  /**
   * 문서 예시의 {@code search_metadata.processed_at} 형식(예: {@code 2023-11-14 08:54:18 UTC}). 실제 응답은
   * ISO-8601이다.
   */
  private static final DateTimeFormatter PROCESSED_AT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'");

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(SerpApiStaySearchClient.class);

  private final RestClient restClient;
  private final String apiKey;
  private final Clock clock;

  /** 429를 받은 뒤 다시 부를 수 있는 시각. null이면 막지 않는다. */
  private volatile Instant blockedUntil;

  /**
   * @param apiKey SerpApi 키. 비어 있으면 부르지 않고 {@code SEARCH_NOT_CONFIGURED}다.
   */
  public SerpApiStaySearchClient(RestClient restClient, String apiKey, Clock clock) {
    this.restClient = restClient;
    this.apiKey = apiKey == null ? "" : apiKey.strip();
    this.clock = clock;
  }

  @Override
  public List<SearchClientResDTO.StayOffer> search(SearchClientReqDTO.Stay request) {
    if (apiKey.isEmpty()) {
      throw new GeneralException(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    }
    if (request.cityName() == null
        || request.cityName().isBlank()
        || request.limit() <= 0
        || request.checkin() == null
        || request.checkout() == null
        || !request.checkout().isAfter(request.checkin())) {
      return List.of();
    }
    if (!available()) {
      throw new GeneralException(SearchErrorCode.SEARCH_BUSY);
    }
    byte[] body;
    try {
      body =
          restClient
              .get()
              .uri(builder -> uri(builder, request))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .body(byte[].class);
    } catch (RestClientResponseException e) {
      // 예외 메시지에는 키가 든 주소가 있어서 원인으로 싣지 않는다.
      int status = e.getStatusCode().value();
      if (status == 429) {
        Instant until = clock.instant().plus(BLOCK_AFTER_429);
        blockedUntil = until;
        log.warn("serpapi rate limited; blocked until {}", until);
        throw new GeneralException(SearchErrorCode.SEARCH_BUSY);
      }
      log.warn("serpapi search failed: status={}", status);
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    } catch (ResourceAccessException e) {
      log.warn("serpapi search timed out: {}", e.getClass().getSimpleName());
      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT);
    } catch (RestClientException e) {
      log.warn("serpapi search failed: {}", e.getClass().getSimpleName());
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    }
    Instant receivedAt = clock.instant();
    Response response;
    try {
      response = body == null || body.length == 0 ? null : JSON.readValue(body, Response.class);
    } catch (JacksonException e) {
      response = null;
    }
    if (response == null) {
      log.warn("serpapi response unreadable");
      return List.of();
    }
    return toOffers(response, request, fetchedAt(response, receivedAt));
  }

  /**
   * SerpApi는 같은 조건을 한 시간 동안 저장한 결과로 돌려주므로, 응답에 적힌 조회 완료 시각({@code processed_at})을 쓴다. 없거나 읽을 수 없거나
   * 받은 시각보다 뒤면 받은 시각이다.
   */
  static Instant fetchedAt(Response response, Instant receivedAt) {
    String processedAt =
        response.searchMetadata() == null ? null : response.searchMetadata().processedAt();
    if (processedAt == null || processedAt.isBlank()) {
      return receivedAt;
    }
    Instant parsed = parseProcessedAt(processedAt.strip());
    return parsed == null || parsed.isAfter(receivedAt) ? receivedAt : parsed;
  }

  /** ISO-8601(실제 응답, 예: {@code 2026-12-01T07:05:01.717Z})이나 문서 예시 형식. 둘 다 아니면 null이다. */
  private static Instant parseProcessedAt(String value) {
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException e) {
      // 문서 예시 형식으로 다시 읽는다.
    }
    try {
      return LocalDateTime.parse(value, PROCESSED_AT).toInstant(ZoneOffset.UTC);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  @Override
  public List<String> providerNames() {
    return List.of("Google Hotels(SerpApi)");
  }

  /** 429를 받은 뒤 한 시간 동안은 false다. 그동안은 한도를 쓰지 않는다. */
  public boolean available() {
    Instant until = blockedUntil;
    return until == null || !clock.instant().isBefore(until);
  }

  /** 값은 모두 URI 변수로 넘긴다. 템플릿에 직접 넣으면 {@code +}가 공백으로 읽히거나 두 번 인코딩된다. */
  private URI uri(UriBuilder builder, SearchClientReqDTO.Stay request) {
    Map<String, Object> vars = new HashMap<>();
    vars.put("engine", "google_hotels");
    vars.put("q", request.cityName().strip() + " hotels");
    vars.put("checkIn", request.checkin().toString());
    vars.put("checkOut", request.checkout().toString());
    vars.put("adults", request.adults());
    vars.put("currency", Money.KRW);
    vars.put("gl", "kr");
    vars.put("hl", "ko");
    vars.put("geoSearch", "true");
    vars.put("apiKey", apiKey);
    builder
        .path("/search.json")
        .queryParam("engine", "{engine}")
        .queryParam("q", "{q}")
        .queryParam("check_in_date", "{checkIn}")
        .queryParam("check_out_date", "{checkOut}")
        .queryParam("adults", "{adults}")
        .queryParam("currency", "{currency}")
        .queryParam("gl", "{gl}")
        .queryParam("hl", "{hl}")
        .queryParam("geo_search", "{geoSearch}");
    Integer rating = rating(request.minReviewScore());
    if (rating != null) {
      vars.put("rating", rating);
      builder.queryParam("rating", "{rating}");
    }
    builder.queryParam("api_key", "{apiKey}");
    return builder.build(vars);
  }

  /**
   * 리뷰 점수 하한(0–10)을 구글 평점 필터로 내림한다. 7 = 3.5+, 8 = 4.0+, 9 = 4.5+. 7 미만이거나 없으면 보내지 않는다. 정확한 하한은 순위를
   * 매길 때 다시 거른다.
   */
  static Integer rating(Double minReviewScore) {
    if (minReviewScore == null || minReviewScore.isNaN() || minReviewScore < 7) {
      return null;
    }
    if (minReviewScore >= 9) {
      return 9;
    }
    return minReviewScore >= 8 ? 8 : 7;
  }

  private static List<SearchClientResDTO.StayOffer> toOffers(
      Response response, SearchClientReqDTO.Stay request, Instant fetchedAt) {
    String status = response.searchMetadata() == null ? null : response.searchMetadata().status();
    if (!"Success".equals(status)) {
      log.warn("serpapi search not successful: status={}", status);
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    }
    if (response.properties() == null && hasText(response.propertyToken())) {
      log.info("serpapi returned a single property; ignored");
      return List.of();
    }
    String currency =
        response.searchParameters() == null ? null : response.searchParameters().currency();
    if (!Money.KRW.equals(currency)) {
      log.warn("serpapi currency not KRW: {}", currency);
      return List.of();
    }
    if (response.properties() == null || response.properties().isEmpty()) {
      log.info("serpapi search empty");
      return List.of();
    }
    List<SearchClientResDTO.StayOffer> offers = new ArrayList<>();
    int skipped = 0;
    for (Property property : response.properties()) {
      if (offers.size() >= request.limit()) {
        break;
      }
      if (property == null || Boolean.TRUE.equals(property.sponsored())) {
        continue;
      }
      try {
        SearchClientResDTO.StayOffer offer = toOffer(property, request, fetchedAt);
        if (offer == null) {
          skipped++;
        } else {
          offers.add(offer);
        }
      } catch (ArithmeticException | IllegalArgumentException e) {
        skipped++;
      }
    }
    if (skipped > 0) {
      log.info("serpapi properties skipped: {} of {}", skipped, response.properties().size());
    }
    return offers;
  }

  /** 토큰·이름·총액이 없으면 null이다. */
  private static SearchClientResDTO.StayOffer toOffer(
      Property property, SearchClientReqDTO.Stay request, Instant fetchedAt) {
    if (!hasText(property.propertyToken()) || !hasText(property.name())) {
      return null;
    }
    BigDecimal total = property.totalRate() == null ? null : property.totalRate().total();
    if (total == null || total.signum() <= 0) {
      return null;
    }
    Money price = Money.krw(total.setScale(0, RoundingMode.HALF_UP).longValueExact());
    String hotelId = hotelId(property.propertyToken());
    Integer hotelClass = property.extractedHotelClass();
    Integer stars = hotelClass != null && hotelClass >= 1 && hotelClass <= 5 ? hotelClass : null;
    Integer reviews = property.reviews();
    Double latitude = null;
    Double longitude = null;
    Coordinates gps = property.gpsCoordinates();
    if (gps != null && finite(gps.latitude()) && finite(gps.longitude())) {
      latitude = gps.latitude();
      longitude = gps.longitude();
    }
    return new SearchClientResDTO.StayOffer(
        SOURCE,
        hotelId,
        hotelId + "-" + request.checkin() + "-" + request.checkout(),
        property.name().strip(),
        stars,
        reviewScore(property.overallRating()),
        reviews != null && reviews >= 0 ? reviews : null,
        null,
        latitude,
        longitude,
        null,
        null,
        null,
        null,
        true,
        price,
        photo(property.images()),
        null,
        fetchedAt);
  }

  /** 긴 토큰은 저장 칸에 맞게 SHA-256 앞 16바이트(32자 hex)로 줄인다. */
  static String hotelId(String token) {
    String id = HOTEL_ID_PREFIX + token;
    if (id.length() <= MAX_HOTEL_ID) {
      return id;
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return HOTEL_ID_PREFIX + HexFormat.of().formatHex(Arrays.copyOf(digest, 16));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 구글 평점(5점 만점)을 10점 만점으로. 범위를 벗어나면 모르는 값이다. */
  static Double reviewScore(Double overallRating) {
    if (overallRating == null
        || !Double.isFinite(overallRating)
        || overallRating <= 0
        || overallRating > 5) {
      return null;
    }
    double score =
        BigDecimal.valueOf(overallRating * 2).setScale(1, RoundingMode.HALF_UP).doubleValue();
    return Math.min(10.0, score);
  }

  private static String photo(List<Image> images) {
    if (images == null) {
      return null;
    }
    return images.stream()
        .filter(image -> image != null && image.thumbnail() != null)
        .map(Image::thumbnail)
        .filter(url -> url.startsWith("https://"))
        .findFirst()
        .orElse(null);
  }

  private static boolean finite(Double value) {
    return value != null && Double.isFinite(value);
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  // ---- SerpApi 응답 형식(필요한 필드만). 광고(ads[])는 읽지 않는다. ----

  /** 목록이면 {@code properties[]}, 숙소 하나의 상세면 최상위 {@code property_token}·{@code name}이 온다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Response(
      @JsonProperty("search_metadata") Metadata searchMetadata,
      @JsonProperty("search_parameters") Parameters searchParameters,
      List<Property> properties,
      @JsonProperty("property_token") String propertyToken,
      String name) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Metadata(String status, @JsonProperty("processed_at") String processedAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Parameters(String currency) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Property(
      String type,
      String name,
      @JsonProperty("property_token") String propertyToken,
      @JsonProperty("gps_coordinates") Coordinates gpsCoordinates,
      @JsonProperty("total_rate") Rate totalRate,
      @JsonProperty("extracted_hotel_class") Integer extractedHotelClass,
      @JsonProperty("overall_rating") Double overallRating,
      Integer reviews,
      List<Image> images,
      Boolean sponsored) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Coordinates(Double latitude, Double longitude) {}

  /** 숙박 전체 금액. 세금·수수료 포함이다. 원화({@code gl=kr}) 응답에는 {@code extracted_lowest}만 온다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Rate(
      @JsonProperty("extracted_after_taxes_fees") BigDecimal extractedAfterTaxesFees,
      @JsonProperty("extracted_lowest") BigDecimal extractedLowest) {

    /** 세후 금액이 있으면 그 값, 없으면 최저가. 둘 다 없으면 null이다. */
    BigDecimal total() {
      return extractedAfterTaxesFees != null ? extractedAfterTaxesFees : extractedLowest;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Image(String thumbnail, @JsonProperty("original_image") String originalImage) {}
}
