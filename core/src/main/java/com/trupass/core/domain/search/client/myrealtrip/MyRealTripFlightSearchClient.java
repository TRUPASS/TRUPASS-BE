package com.trupass.core.domain.search.client.myrealtrip;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.search.client.CityAirports;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * 마이리얼트립 MCP 국제선 항공 검색({@code searchInternationalFlights}). 원화 왕복 운임이다. 공항 코드만 받아서 도시 코드는 {@link
 * CityAirports#primary(String)}로 바꾼다(서울은 인천만). 출발·도착이 모두 한국이면 국내선이라 부르지 않는다.
 *
 * <p>약관상 상업적으로 쓰려면 서면 허가가 필요해서 기본은 꺼져 있다({@code trupass.search.myrealtrip.enabled}). 개발·데모에서만 켠다.
 *
 * <p>{@code price.total}은 성인 전체 합계다(성인 1명·2명 실측에서 같은 여정이 정확히 2배). offer id를 주지 않아서 편명·출발 시각·금액으로
 * 만든다. 예약에 쓸 수 있는 id가 아니다. 경유 횟수는 여기서 거르고, 출발 시각 범위는 거르지 않는다(순위를 매길 때 본다).
 */
public class MyRealTripFlightSearchClient implements FlightSearchClient {
  public static final String SOURCE = "MYREALTRIP";
  static final String TOOL = "searchInternationalFlights";
  private static final String PROVIDER_NAME = "마이리얼트립";
  private static final String ID_PREFIX = "MRT-";

  /** {@code CityCatalog}의 한국 도시와 그 공항. */
  private static final Set<String> KOREAN_CODES = Set.of("SEL", "ICN", "GMP", "PUS", "CJU");

  private static final int MAX_RESULTS = 50;
  private static final int MAX_AIRLINE_NAME = 100;
  private static final Pattern AIRPORT = Pattern.compile("[A-Z]{3}");
  private static final Pattern CARRIER = Pattern.compile("[0-9A-Z]{2,3}");
  private static final Pattern FLIGHT_NUMBER = Pattern.compile("[0-9A-Z]{1,8}");
  private static final Logger log = LoggerFactory.getLogger(MyRealTripFlightSearchClient.class);

  private final MyRealTripMcp mcp;

  public MyRealTripFlightSearchClient(MyRealTripMcp mcp) {
    this.mcp = Objects.requireNonNull(mcp, "mcp");
  }

  @Override
  public List<SearchClientResDTO.FlightOffer> search(SearchClientReqDTO.Flight request) {
    if (KOREAN_CODES.contains(request.originCityCode())
        && KOREAN_CODES.contains(request.destinationCityCode())) {
      return List.of();
    }
    Optional<JsonNode> content =
        mcp.callTool(TOOL, arguments(request), SearchErrorCode.FLIGHT_SEARCH_FAILED);
    if (content.isEmpty()) {
      return List.of();
    }
    JsonNode items = content.get().path("result").path("items");
    if (!items.isArray()) {
      log.warn("myrealtrip flights: response has no result.items");
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    return toOffers(items, request.maxConnections());
  }

  @Override
  public List<String> providerNames() {
    return List.of(PROVIDER_NAME);
  }

  private static Map<String, Object> arguments(SearchClientReqDTO.Flight request) {
    Map<String, Object> passengers = new LinkedHashMap<>();
    passengers.put("adults", request.adults());
    passengers.put("children", 0);
    passengers.put("infants", 0);
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("tripType", "ROUND_TRIP");
    arguments.put("origin", CityAirports.primary(request.originCityCode()));
    arguments.put("destination", CityAirports.primary(request.destinationCityCode()));
    arguments.put("departDate", request.departureDate().toString());
    arguments.put("returnDate", request.returnDate().toString());
    arguments.put("passengers", passengers);
    arguments.put("cabinClass", "ECONOMY");
    arguments.put("directFlightOnly", request.maxConnections() == 0);
    arguments.put("maxResults", MAX_RESULTS);
    return arguments;
  }

  /** 해석하지 못한 항목은 버리고 debug 로그만 남긴다. 편도 하나라도 경유가 {@code maxConnections}보다 많으면 뺀다. */
  static List<SearchClientResDTO.FlightOffer> toOffers(JsonNode items, int maxConnections) {
    Map<String, String> airlineNames = airlineNames(items);
    List<SearchClientResDTO.FlightOffer> result = new ArrayList<>();
    int skipped = 0;
    int tooManyStops = 0;
    for (JsonNode node : items) {
      SearchClientResDTO.FlightOffer offer;
      try {
        offer = toOffer(MyRealTripMcp.convert(node, Item.class), airlineNames);
      } catch (JacksonException
          | DateTimeException
          | IllegalArgumentException
          | NullPointerException
          | ArithmeticException e) {
        skipped++;
        log.debug("myrealtrip flight skipped: {}", e.toString());
        continue;
      }
      if (offer.slices().stream().anyMatch(slice -> slice.stops() > maxConnections)) {
        tooManyStops++;
        continue;
      }
      result.add(offer);
    }
    log.debug(
        "myrealtrip flights: mapped={} skipped={} tooManyStops={}",
        result.size(),
        skipped,
        tooManyStops);
    return result;
  }

  private static SearchClientResDTO.FlightOffer toOffer(
      Item item, Map<String, String> airlineNames) {
    Price price = Objects.requireNonNull(item.price(), "price");
    if (!Money.KRW.equals(price.currency()) || price.total() == null) {
      throw new IllegalArgumentException("not a KRW price: " + price);
    }
    long total = price.total().longValueExact();
    if (total <= 0) {
      throw new IllegalArgumentException("price must be positive: " + total);
    }
    Airline airline = Objects.requireNonNull(item.airline(), "airline");
    String ownerCode = carrierCode(airline.code());
    if (ownerCode == null) {
      throw new IllegalArgumentException("invalid airline code: " + airline.code());
    }
    String ownerName =
        MyRealTripMcp.truncate(
            hasText(airline.name()) ? airline.name().strip() : ownerCode, MAX_AIRLINE_NAME);
    List<Leg> legs =
        Objects.requireNonNull(item.legs(), "legs").stream()
            .sorted(
                Comparator.comparing(
                    Leg::legIndex, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
    if (legs.size() != 2) {
      throw new IllegalArgumentException("round trip needs 2 legs: " + legs.size());
    }
    List<SearchClientResDTO.FlightSlice> slices =
        legs.stream().map(leg -> toSlice(leg, airlineNames)).toList();
    return new SearchClientResDTO.FlightOffer(
        SOURCE, offerId(slices, total), ownerCode, ownerName, Money.krw(total), null, slices, null);
  }

  private static SearchClientResDTO.FlightSlice toSlice(Leg leg, Map<String, String> airlineNames) {
    List<Segment> raw = leg.segments();
    if (raw == null || raw.isEmpty()) {
      throw new IllegalArgumentException("leg has no segments");
    }
    List<SearchClientResDTO.FlightSegment> segments = new ArrayList<>();
    for (int i = 0; i < raw.size(); i++) {
      segments.add(toSegment(raw.get(i), leg, i == 0, i == raw.size() - 1, airlineNames));
    }
    String origin = airport(leg.origin(), segments.getFirst().originAirport());
    String destination = airport(leg.destination(), segments.getLast().destinationAirport());
    LocalDateTime departingAt =
        dateTime(leg.departDate(), leg.departTime(), segments.getFirst().departingAt());
    LocalDateTime arrivingAt =
        dateTime(leg.arriveDate(), leg.arriveTime(), segments.getLast().arrivingAt());
    Duration duration =
        leg.durationMinutes() == null || leg.durationMinutes() <= 0
            ? null
            : Duration.ofMinutes(leg.durationMinutes());
    return new SearchClientResDTO.FlightSlice(
        origin, destination, departingAt, arrivingAt, duration, segments);
  }

  /** 구간 공항·시각이 비어 있으면 편도의 첫 출발·마지막 도착 값으로 채운다. 그래도 없으면 버린다. */
  private static SearchClientResDTO.FlightSegment toSegment(
      Segment segment, Leg leg, boolean first, boolean last, Map<String, String> airlineNames) {
    String code = carrierCode(segment.airlineCode());
    if (code == null) {
      throw new IllegalArgumentException("invalid carrier code: " + segment.airlineCode());
    }
    String name =
        hasText(segment.airlineName())
            ? segment.airlineName().strip()
            : airlineNames.getOrDefault(code, code);
    Point departure =
        segment.departure() == null ? new Point(null, null, null) : segment.departure();
    Point arrival = segment.arrival() == null ? new Point(null, null, null) : segment.arrival();
    String origin = airport(departure.cityCode(), first ? leg.origin() : null);
    String destination = airport(arrival.cityCode(), last ? leg.destination() : null);
    LocalDateTime departingAt =
        dateTime(
            departure.date(),
            departure.time(),
            first ? optionalDateTime(leg.departDate(), leg.departTime()) : null);
    LocalDateTime arrivingAt =
        dateTime(
            arrival.date(),
            arrival.time(),
            last ? optionalDateTime(leg.arriveDate(), leg.arriveTime()) : null);
    String operatingCode = operatingCarrierCode(segment.operatingCarrier());
    if (code.equals(operatingCode)) {
      operatingCode = null;
    }
    String operatingName =
        operatingCode == null
            ? null
            : operatingCarrierName(segment.operatingCarrier(), operatingCode, airlineNames);
    return new SearchClientResDTO.FlightSegment(
        flightNumber(code, segment.flightNumber()),
        code,
        MyRealTripMcp.truncate(name, MAX_AIRLINE_NAME),
        operatingCode,
        operatingName,
        origin,
        destination,
        departingAt,
        arrivingAt);
  }

  /**
   * 편명 항공사 코드 + 앞자리 0을 뺀 번호. {@code ("RS", "0267")} → {@code RS267}. 번호에 항공사 코드가 붙어 와도({@code
   * KE0701}) 한 번만 붙인다.
   */
  static String flightNumber(String carrierCode, String number) {
    if (number == null) {
      throw new IllegalArgumentException("flight number is missing");
    }
    String digits = number.strip().toUpperCase(Locale.ROOT);
    if (digits.startsWith(carrierCode) && digits.length() > carrierCode.length()) {
      digits = digits.substring(carrierCode.length());
    }
    if (!FLIGHT_NUMBER.matcher(digits).matches()) {
      throw new IllegalArgumentException("invalid flight number: " + number);
    }
    String stripped = digits.replaceFirst("^0+", "");
    return carrierCode + (stripped.isEmpty() ? "0" : stripped);
  }

  /** 응답 전체에서 항공사 코드 → 이름. 운항 항공사는 코드만 오므로 이름을 여기서 찾는다. */
  private static Map<String, String> airlineNames(JsonNode items) {
    Map<String, String> names = new HashMap<>();
    for (JsonNode item : items) {
      putName(names, item.path("airline").path("code"), item.path("airline").path("name"));
      for (JsonNode leg : item.path("legs")) {
        for (JsonNode segment : leg.path("segments")) {
          putName(names, segment.path("airlineCode"), segment.path("airlineName"));
        }
      }
    }
    return names;
  }

  private static void putName(Map<String, String> names, JsonNode code, JsonNode name) {
    String carrier = code.isString() ? carrierCode(code.stringValue()) : null;
    if (carrier != null && name.isString() && !name.stringValue().isBlank()) {
      names.putIfAbsent(carrier, name.stringValue().strip());
    }
  }

  /** {@code operatingCarrier}는 코드 문자열({@code "KE"})로 온다. 객체({@code {code, name}})여도 읽는다. */
  private static String operatingCarrierCode(JsonNode operatingCarrier) {
    if (operatingCarrier == null) {
      return null;
    }
    if (operatingCarrier.isString()) {
      return carrierCode(operatingCarrier.stringValue());
    }
    JsonNode code = operatingCarrier.path("code");
    return code.isString() ? carrierCode(code.stringValue()) : null;
  }

  private static String operatingCarrierName(
      JsonNode operatingCarrier, String code, Map<String, String> airlineNames) {
    JsonNode name = operatingCarrier.path("name");
    if (name.isString() && !name.stringValue().isBlank()) {
      return MyRealTripMcp.truncate(name.stringValue().strip(), MAX_AIRLINE_NAME);
    }
    return MyRealTripMcp.truncate(airlineNames.get(code), MAX_AIRLINE_NAME);
  }

  /** 대문자 영숫자 2–3자면 코드, 아니면 {@code null}. */
  private static String carrierCode(String value) {
    if (value == null) {
      return null;
    }
    String code = value.strip().toUpperCase(Locale.ROOT);
    return CARRIER.matcher(code).matches() ? code : null;
  }

  private static String airport(String value, String fallback) {
    for (String candidate : new String[] {value, fallback}) {
      if (candidate != null) {
        String code = candidate.strip().toUpperCase(Locale.ROOT);
        if (AIRPORT.matcher(code).matches()) {
          return code;
        }
      }
    }
    throw new IllegalArgumentException("invalid airport: " + value);
  }

  private static LocalDateTime dateTime(String date, String time, LocalDateTime fallback) {
    LocalDateTime parsed = optionalDateTime(date, time);
    if (parsed != null) {
      return parsed;
    }
    if (fallback == null) {
      throw new IllegalArgumentException("missing date/time: " + date + " " + time);
    }
    return fallback;
  }

  /** {@code "2027-01-20"} + {@code "16:40"}. 둘 중 하나라도 비어 있으면 {@code null}, 형식이 틀리면 예외. */
  private static LocalDateTime optionalDateTime(String date, String time) {
    if (!hasText(date) || !hasText(time)) {
      return null;
    }
    String d = date.strip();
    String t = time.strip();
    LocalDate day =
        d.length() == 8 ? LocalDate.parse(d, DateTimeFormatter.BASIC_ISO_DATE) : LocalDate.parse(d);
    if (t.length() == 4 && t.chars().allMatch(Character::isDigit)) {
      t = t.substring(0, 2) + ":" + t.substring(2);
    }
    return day.atTime(LocalTime.parse(t));
  }

  /** 편명·출발 시각·금액이 같으면 같은 id. 예약에 쓰는 id가 아니라 같은 offer를 알아보는 용도다. */
  static String offerId(List<SearchClientResDTO.FlightSlice> slices, long total) {
    StringBuilder key = new StringBuilder();
    for (SearchClientResDTO.FlightSlice slice : slices) {
      for (SearchClientResDTO.FlightSegment segment : slice.segments()) {
        key.append(segment.flightNumber()).append('@').append(segment.departingAt()).append(';');
      }
      key.append('/');
    }
    key.append(total);
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(key.toString().getBytes(StandardCharsets.UTF_8));
      return ID_PREFIX + HexFormat.of().formatHex(hash, 0, 8);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  // ---- 마이리얼트립 응답 형식(필요한 필드만) ----

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Item(Airline airline, Price price, List<Leg> legs) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Airline(String code, String name) {}

  /** {@code total}은 성인 전체 합계(원). */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Price(String currency, BigDecimal total) {}

  /** 편도 하나. 날짜·시각은 각 공항 현지 시각이다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Leg(
      Integer legIndex,
      String origin,
      String destination,
      String departDate,
      String departTime,
      String arriveDate,
      String arriveTime,
      Integer durationMinutes,
      List<Segment> segments) {}

  /** {@code flightNumber}는 항공사 코드 없이 0을 채운 번호({@code "0267"})다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Segment(
      String airlineCode,
      String airlineName,
      String flightNumber,
      Point departure,
      Point arrival,
      JsonNode operatingCarrier) {}

  /** {@code cityCode}에는 공항 코드가 온다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Point(String cityCode, String date, String time) {}
}
