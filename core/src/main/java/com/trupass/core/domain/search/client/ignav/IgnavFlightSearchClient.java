package com.trupass.core.domain.search.client.ignav;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.search.client.CityAirports;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ignav 왕복 운임 API(유료, 실제 운임). HTTP 200마다 과금되므로 PaidFlightSearchClient 뒤에서만 부른다.
 *
 * <ul>
 *   <li>{@code POST /fares/round-trip}에 한국 시장({@code market=KR})·일반석으로 묻는다. 스키마가 모르는 필드를 받지 않아서 정한
 *       필드만 보낸다.
 *   <li>도시 코드(예: {@code SEL})를 받지 않으면 대표 공항(인천)으로 한 번 다시 부르고, 그 도시는 다음부터 처음부터 대표 공항으로 보낸다.
 *   <li>가격은 일행 전체 합계다. 인원수를 곱하지 않는다. 원화로 바꿀 수 없는 통화의 항공권은 버린다.
 *   <li>키·결제 오류(401, 402, 이메일 미인증 403, 월 지출 한도 429)를 받으면 다시 시작할 때까지 부르지 않는다.
 * </ul>
 */
public final class IgnavFlightSearchClient implements FlightSearchClient {
  public static final String SOURCE = "IGNAV";
  static final int MAX_RESULTS = 200;

  /** 한 검색에서 부를 수 있는 최대 횟수(처음 + 도시 코드를 대표 공항으로 바꾼 재시도 둘). */
  private static final int MAX_CALLS = 3;

  private static final Pattern CARRIER = Pattern.compile("[A-Z0-9]{2,3}");
  private static final Pattern AIRPORT = Pattern.compile("[A-Z]{3}");
  private static final Pattern NUMBER = Pattern.compile("[0-9]{1,5}[A-Z]?");
  private static final String INVALID_AIRPORT_CODE = "invalid_airport_code";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(IgnavFlightSearchClient.class);

  private final RestClient restClient;
  private final boolean configured;
  private final Set<String> convertible;

  /** 도시 코드를 거절당한 도시. 다음부터는 대표 공항 코드로 보낸다. */
  private final Set<String> metroRejected = ConcurrentHashMap.newKeySet();

  /** 키·결제 오류로 멈췄는지. 다시 시작할 때까지 유지한다. */
  private volatile boolean disabled;

  /**
   * @param apiKey Ignav API 키. 비어 있으면 부르지 않고 {@code SEARCH_NOT_CONFIGURED}다.
   * @param convertibleCurrencies 원화로 바꿀 수 있는 통화(고정 환율 표의 통화). 원화는 늘 포함한다.
   */
  public IgnavFlightSearchClient(
      RestClient restClient, String apiKey, Set<String> convertibleCurrencies) {
    this.configured = apiKey != null && !apiKey.isBlank();
    this.restClient =
        configured
            ? restClient.mutate().defaultHeader("X-Api-Key", apiKey.strip()).build()
            : restClient;
    Set<String> currencies = new HashSet<>(convertibleCurrencies);
    currencies.add(Money.KRW);
    this.convertible = Set.copyOf(currencies);
  }

  @Override
  public List<SearchClientResDTO.FlightOffer> search(SearchClientReqDTO.Flight request) {
    if (!configured || disabled) {
      throw new GeneralException(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    }
    String origin = request.originCityCode();
    String destination = request.destinationCityCode();
    String sendOrigin = initialCode(origin);
    String sendDestination = initialCode(destination);
    byte[] body = null;
    for (int call = 1; ; call++) {
      try {
        body = post(toRequest(request, sendOrigin, sendDestination));
        break;
      } catch (RestClientResponseException e) {
        ErrorBody error = errorBody(e);
        if (call < MAX_CALLS
            && e.getStatusCode().value() == 400
            && INVALID_AIRPORT_CODE.equals(error.code())) {
          boolean originSide = !"destination".equals(error.field());
          boolean destinationSide = !"origin".equals(error.field());
          boolean changed = false;
          if (originSide && sentAsMetro(origin, sendOrigin)) {
            sendOrigin = rejectMetro(origin);
            changed = true;
          }
          if (destinationSide && sentAsMetro(destination, sendDestination)) {
            sendDestination = rejectMetro(destination);
            changed = true;
          }
          if (changed) {
            continue;
          }
        }
        return onError(e, error);
      } catch (ResourceAccessException e) {
        throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT, e);
      } catch (RestClientException e) {
        log.warn("ignav search failed: {}", e.getClass().getSimpleName());
        throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED, e);
      }
    }
    Response response;
    try {
      response = body == null ? null : JSON.readValue(body, Response.class);
    } catch (JacksonException e) {
      response = null;
    }
    if (response == null) {
      log.warn("ignav response unreadable");
      return List.of();
    }
    return toOffers(response, request);
  }

  @Override
  public List<String> providerNames() {
    return List.of("Ignav");
  }

  /** 키·결제 오류로 멈추지 않았으면 true다. 멈춘 동안은 한도를 쓰지 않는다. */
  public boolean available() {
    return !disabled;
  }

  private byte[] post(FareRequest body) {
    return restClient
        .post()
        .uri("/fares/round-trip")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .body(byte[].class);
  }

  private static FareRequest toRequest(
      SearchClientReqDTO.Flight request, String origin, String destination) {
    int maxConnections = request.maxConnections();
    // departure_time_range 등 다른 필드는 보내지 않는다(스키마가 모르는 필드면 400 invalid_request_body).
    return new FareRequest(
        origin,
        destination,
        request.departureDate().toString(),
        request.returnDate().toString(),
        request.adults(),
        "economy",
        maxConnections > 2 ? null : Math.max(0, maxConnections),
        "KR");
  }

  /** 처음 보낼 코드. 거절당한 도시나 공항 코드가 다른 단일 공항 도시(SPK→CTS)는 대표 공항, 나머지는 받은 코드 그대로다. */
  private String initialCode(String city) {
    if (metroRejected.contains(city)) {
      return CityAirports.primary(city);
    }
    List<String> airports = CityAirports.all(city);
    if (airports.size() == 1 && !airports.getFirst().equals(city)) {
      return airports.getFirst();
    }
    return city;
  }

  /** 공항이 여럿이고 대표 공항 코드와 다른 도시 코드(SEL, TYO, OSA)인지. */
  private static boolean isMetro(String city) {
    List<String> airports = CityAirports.all(city);
    return airports.size() > 1 && !airports.getFirst().equals(city);
  }

  private static boolean sentAsMetro(String city, String sent) {
    return isMetro(city) && city.equals(sent);
  }

  private String rejectMetro(String city) {
    String primary = CityAirports.primary(city);
    metroRejected.add(city);
    log.info("ignav does not accept city code {}, using {} from now on", city, primary);
    return primary;
  }

  /** 응답 본문은 로그에 남기지 않는다. 상태·오류 코드·필드만 남긴다. */
  private List<SearchClientResDTO.FlightOffer> onError(
      RestClientResponseException e, ErrorBody error) {
    int status = e.getStatusCode().value();
    String code = error.code();
    if (status == 424) {
      log.info("ignav search unsupported: code={}", code);
      return List.of();
    }
    if (status == 401
        || status == 402
        || (status == 403 && "email_not_verified".equals(code))
        || (status == 429 && "monthly_spend_limit_reached".equals(code))) {
      disabled = true;
      log.warn("ignav disabled until restart: status={} code={}", status, code);
      throw new GeneralException(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    }
    log.warn("ignav search failed: status={} code={} field={}", status, code, error.field());
    // 키는 헤더에만 있어서 예외 메시지(주소·상태)에 들어가지 않는다.
    throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED, e);
  }

  /** 오류 본문 {@code {"error":{"type","code","message","field"}}}. 읽지 못하면 code·field가 null이다. */
  private static ErrorBody errorBody(RestClientResponseException e) {
    try {
      byte[] bytes = e.getResponseBodyAsByteArray();
      if (bytes.length == 0) {
        return ErrorBody.EMPTY;
      }
      ErrorEnvelope envelope = JSON.readValue(bytes, ErrorEnvelope.class);
      return envelope == null || envelope.error() == null ? ErrorBody.EMPTY : envelope.error();
    } catch (RuntimeException ignored) {
      return ErrorBody.EMPTY;
    }
  }

  /**
   * 항공권 목록. 해석하지 못한 항공권은 하나씩 버리고 센다. 경유가 적고 싼 순서로 {@link #MAX_RESULTS}개까지 둔다.
   *
   * @param request 경유 제한을 본다.
   */
  List<SearchClientResDTO.FlightOffer> toOffers(
      Response response, SearchClientReqDTO.Flight request) {
    List<JsonNode> itineraries = response.itineraries();
    if (itineraries == null || itineraries.isEmpty()) {
      return List.of();
    }
    Instant fetchedAt = fetchedAt(response.observedAt());
    int maxConnections = Math.max(0, request.maxConnections());
    List<SearchClientResDTO.FlightOffer> offers = new ArrayList<>();
    int skipped = 0;
    for (JsonNode node : itineraries) {
      try {
        offers.add(toOffer(JSON.treeToValue(node, Itinerary.class), maxConnections, fetchedAt));
      } catch (IllegalArgumentException
          | ArithmeticException
          | DateTimeParseException
          | JacksonException
          | NullPointerException e) {
        skipped++;
      }
    }
    if (skipped == 0) {
      log.info("ignav itineraries mapped: {} of {}", offers.size(), itineraries.size());
    } else {
      log.warn("ignav itineraries skipped: {} of {}", skipped, itineraries.size());
    }
    return offers.stream()
        .sorted(
            Comparator.comparingInt(IgnavFlightSearchClient::totalStops)
                .thenComparingLong(offer -> offer.price().amount()))
        .limit(MAX_RESULTS)
        .toList();
  }

  private static int totalStops(SearchClientResDTO.FlightOffer offer) {
    return offer.slices().stream().mapToInt(SearchClientResDTO.FlightSlice::stops).sum();
  }

  private SearchClientResDTO.FlightOffer toOffer(
      Itinerary itinerary, int maxConnections, Instant fetchedAt) {
    if (!hasText(itinerary.ignavId())) {
      throw new IllegalArgumentException("ignav_id is missing");
    }
    Money price = price(itinerary.price());
    Slice outbound = toSlice(itinerary.outbound(), maxConnections);
    Slice inbound = toSlice(itinerary.inbound(), maxConnections);
    Bags bags = itinerary.bags();
    Integer checkedBags =
        bags != null && bags.checked() != null && bags.checked() >= 0 ? bags.checked() : null;
    return new SearchClientResDTO.FlightOffer(
        SOURCE,
        itinerary.ignavId(),
        outbound.slice().segments().getFirst().carrierCode(),
        outbound.carrierName(),
        price,
        null,
        List.of(outbound.slice(), inbound.slice()),
        checkedBags,
        fetchedAt);
  }

  /** 일행 전체 합계를 통화 최소 단위로. 자릿수보다 긴 소수는 반올림한다(KRW 1258600.5 → 1258601). */
  private Money price(Price price) {
    if (price == null || price.amount() == null || price.amount().signum() <= 0) {
      throw new IllegalArgumentException("invalid price");
    }
    String currency = price.currency();
    if (currency == null || !convertible.contains(currency)) {
      throw new IllegalArgumentException("currency not convertible: " + currency);
    }
    int digits = Currency.getInstance(currency).getDefaultFractionDigits();
    return Money.fromDecimal(price.amount().setScale(digits, RoundingMode.HALF_UP), currency);
  }

  /** 편도 하나와 그 편도의 항공사 이름(구간마다 항공사가 같을 때만, 아니면 null). */
  private record Slice(SearchClientResDTO.FlightSlice slice, String carrierName) {}

  private static Slice toSlice(Leg leg, int maxConnections) {
    if (leg == null || leg.segments() == null || leg.segments().isEmpty()) {
      throw new IllegalArgumentException("leg has no segments");
    }
    List<Segment> raw = leg.segments();
    if (raw.size() - 1 > maxConnections) {
      throw new IllegalArgumentException("too many stops: " + (raw.size() - 1));
    }
    String firstCode = code(CARRIER, raw.getFirst().marketingCarrierCode());
    boolean uniform =
        raw.stream().allMatch(segment -> firstCode.equals(segment.marketingCarrierCode()));
    String carrierName = uniform && hasText(leg.carrier()) ? leg.carrier() : null;
    List<SearchClientResDTO.FlightSegment> segments =
        raw.stream().map(segment -> toSegment(segment, carrierName)).toList();
    // 내린 공항에서 다음 편을 타야 한다. 공항을 옮기는 환승은 추천하지 않는다.
    for (int i = 1; i < segments.size(); i++) {
      String arrived = segments.get(i - 1).destinationAirport();
      String departs = segments.get(i).originAirport();
      if (!arrived.equals(departs)) {
        throw new IllegalArgumentException(
            "connection changes airport: " + arrived + "→" + departs);
      }
    }
    Integer minutes = leg.durationMinutes();
    return new Slice(
        new SearchClientResDTO.FlightSlice(
            segments.getFirst().originAirport(),
            segments.getLast().destinationAirport(),
            segments.getFirst().departingAt(),
            segments.getLast().arrivingAt(),
            minutes != null && minutes > 0 ? Duration.ofMinutes(minutes) : null,
            segments),
        carrierName);
  }

  /** 운항 항공사는 이름만 와서 코드와 함께 비워 둔다. 시각은 공항 현지 시각이다. */
  private static SearchClientResDTO.FlightSegment toSegment(Segment segment, String carrierName) {
    String carrier = code(CARRIER, segment.marketingCarrierCode());
    return new SearchClientResDTO.FlightSegment(
        flightNumber(carrier, segment.flightNumber()),
        carrier,
        carrierName,
        null,
        null,
        code(AIRPORT, segment.departureAirport()),
        code(AIRPORT, segment.arrivalAirport()),
        LocalDateTime.parse(segment.departureTimeLocal()),
        LocalDateTime.parse(segment.arrivalTimeLocal()));
  }

  /** DB 칸(공항 3자, 항공사 3자 이하)에 맞지 않는 코드면 그 항공권을 버린다. */
  private static String code(Pattern pattern, String value) {
    if (value == null || !pattern.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid code: " + value);
    }
    return value;
  }

  private static Instant fetchedAt(String observedAt) {
    if (observedAt == null) {
      return null;
    }
    try {
      return Instant.parse(observedAt);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /**
   * 편명 항공사 코드 + 앞의 0을 뗀 번호. Kiwi와 같은 규칙이라 같은 편을 하나로 합칠 수 있다. {@code "0703"}·{@code "KE 0703"} →
   * {@code "KE703"}. 숫자가 아니면 버린다.
   */
  static String flightNumber(String carrier, String flightNumber) {
    if (flightNumber == null) {
      throw new IllegalArgumentException("flight number is missing");
    }
    String number = flightNumber.strip();
    if (number.startsWith(carrier)) {
      number = number.substring(carrier.length()).strip();
    }
    if (!NUMBER.matcher(number).matches()) {
      throw new IllegalArgumentException("invalid flight number: " + flightNumber);
    }
    return carrier + number.replaceFirst("^0+(?=[0-9])", "");
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  // ---- Ignav 요청 형식 ----

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record FareRequest(
      String origin,
      String destination,
      @JsonProperty("departure_date") String departureDate,
      @JsonProperty("return_date") String returnDate,
      int adults,
      @JsonProperty("cabin_class") String cabinClass,
      @JsonProperty("max_stops") Integer maxStops,
      String market) {}

  // ---- Ignav 응답 형식(필요한 필드만) ----

  /** 항공권은 하나씩 읽는다. 하나가 깨져도 나머지는 쓴다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Response(@JsonProperty("observed_at") String observedAt, List<JsonNode> itineraries) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Itinerary(
      Price price,
      Leg outbound,
      Leg inbound,
      @JsonProperty("cabin_class") String cabinClass,
      Bags bags,
      @JsonProperty("ignav_id") String ignavId) {}

  /** 일행 전체 합계. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Price(BigDecimal amount, String currency, String status) {}

  /** 포함 수하물 개수. 1인 기준이다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Bags(@JsonProperty("carry_on") Integer carryOn, Integer checked) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Leg(
      String carrier,
      @JsonProperty("duration_minutes") Integer durationMinutes,
      List<Segment> segments) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Segment(
      @JsonProperty("marketing_carrier_code") String marketingCarrierCode,
      @JsonProperty("flight_number") String flightNumber,
      @JsonProperty("operating_carrier_name") String operatingCarrierName,
      @JsonProperty("departure_airport") String departureAirport,
      @JsonProperty("departure_time_local") String departureTimeLocal,
      @JsonProperty("arrival_airport") String arrivalAirport,
      @JsonProperty("arrival_time_local") String arrivalTimeLocal,
      @JsonProperty("duration_minutes") Integer durationMinutes,
      String aircraft) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorEnvelope(ErrorBody error) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorBody(String type, String code, String message, String field) {
    static final ErrorBody EMPTY = new ErrorBody(null, null, null, null);
  }
}
