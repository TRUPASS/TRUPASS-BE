package com.trupass.core.domain.search.client.kiwi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
 * Kiwi.com 공개 MCP 서버 항공 검색. 키 없이 JSON-RPC {@code tools/call}로 {@code search-flight} 도구를 한 번 부른다.
 * Duffel과 함께 불러 한국 항공사(대한항공·아시아나·제주항공·진에어·트리니티항공(옛 티웨이항공)·에어부산·에어서울·이스타) 편을 더 찾는다.
 *
 * <ul>
 *   <li>도시 코드(예: {@code SEL})를 그대로 보낸다. Kiwi가 그 도시 공항(인천·김포)을 함께 찾는다.
 *   <li>응답은 SSE(줄 끝 CRLF)다. 마지막 {@code data:} 이벤트의 JSON에서 항공권을 싼 순서로 최대 15개 읽는다.
 *   <li>가격과 수하물 개수는 전체 인원 합계다.
 *   <li>따로 산 표를 이어 붙인 셀프 환승과 같은 도시 안에서 공항을 바꾸는 환승(인천 도착 → 김포 출발)은 요청에서 끈다. 공항을 바꾸는 환승은 응답에 섞여 와도 구간
 *       공항으로 알아보고 버린다. 셀프 환승은 응답에 알아볼 필드가 없어서 요청에서 끄는 것에만 기댄다.
 * </ul>
 *
 * <p>약관상 서면 허가 없이 상업적으로 쓸 수 없어서 기본으로 꺼 둔다({@code trupass.search.kiwi.enabled}). 개발·데모에서만 켠다.
 */
public class KiwiFlightSearchClient implements FlightSearchClient {
  public static final String SOURCE = "KIWI";
  private static final String TOOL = "search-flight";
  private static final int MAX_RESULTS = 15;
  private static final DateTimeFormatter DD_MM_YYYY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
  private static final Pattern AIRPORT = Pattern.compile("[A-Z]{3}");
  private static final Pattern CARRIER = Pattern.compile("[A-Z0-9]{2,3}");
  private static final Pattern NUMBER = Pattern.compile("[0-9]{1,5}[A-Z]?");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(KiwiFlightSearchClient.class);

  private final RestClient restClient;

  public KiwiFlightSearchClient(RestClient restClient) {
    this.restClient = restClient;
  }

  @Override
  public List<SearchClientResDTO.FlightOffer> search(SearchClientReqDTO.Flight request) {
    byte[] body;
    try {
      // Accept에 SSE가 없으면 서버가 406을 준다.
      body =
          restClient
              .post()
              .uri("/")
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
              .body(toRequest(request))
              .retrieve()
              .body(byte[].class);
    } catch (RestClientResponseException e) {
      log.warn(
          "kiwi search failed: status={} body={}",
          e.getStatusCode().value(),
          abbreviate(e.getResponseBodyAsString(StandardCharsets.UTF_8)));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED, e);
    } catch (ResourceAccessException e) {
      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT, e);
    } catch (RestClientException e) {
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED, e);
    }
    // text/event-stream에 charset이 없어서 직접 UTF-8로 읽는다.
    String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
    return toOffers(parse(text), request.adults());
  }

  @Override
  public List<String> providerNames() {
    return List.of("Kiwi.com");
  }

  private static RpcRequest toRequest(SearchClientReqDTO.Flight request) {
    // 출발 시간대와 항공사 조건은 보내지 않는다.
    SearchArguments arguments =
        new SearchArguments(
            request.originCityCode(),
            request.destinationCityCode(),
            request.departureDate().format(DD_MM_YYYY),
            request.returnDate().format(DD_MM_YYYY),
            request.adults(),
            0,
            0,
            Money.KRW,
            "ko",
            "price",
            request.maxConnections(),
            false,
            false);
    return new RpcRequest("2.0", 1, "tools/call", new ToolCall(TOOL, arguments));
  }

  /** SSE면 마지막 이벤트의 JSON을, 서버가 JSON으로 답하면 본문을 그대로 읽는다. */
  static RpcResponse parse(String body) {
    String json = body.strip().startsWith("{") ? body : lastEventData(body);
    if (json == null || json.isBlank()) {
      log.warn("kiwi search failed: no data in response body={}", abbreviate(body));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    try {
      return JSON.readValue(json, RpcResponse.class);
    } catch (JacksonException e) {
      log.warn("kiwi search failed: unreadable response body={}", abbreviate(json));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED, e);
    }
  }

  /**
   * SSE 본문에서 마지막 이벤트의 {@code data:} 값. 줄 끝은 CRLF·LF·CR을 모두 받고, 한 이벤트에 {@code data:} 줄이 여럿이면 줄바꿈으로
   * 잇는다. 없으면 {@code null}.
   */
  static String lastEventData(String body) {
    String last = null;
    StringBuilder event = null;
    for (String line : body.lines().toList()) {
      if (line.isEmpty()) {
        if (event != null) {
          last = event.toString();
          event = null;
        }
      } else if (line.startsWith("data:")) {
        String value = line.substring("data:".length());
        value = value.startsWith(" ") ? value.substring(1) : value;
        if (event == null) {
          event = new StringBuilder(value);
        } else {
          event.append('\n').append(value);
        }
      }
    }
    return event != null ? event.toString() : last;
  }

  /**
   * 오류는 JSON-RPC {@code error} → 도구 {@code isError} → 검색 {@code error} 순서로 본다. 결과가 없으면 빈 목록이다. 해석하지
   * 못한 항공권은 버리고 debug 로그만 남긴다. 금액을 짐작해서 채우지 않는다.
   */
  static List<SearchClientResDTO.FlightOffer> toOffers(RpcResponse response, int adults) {
    if (response.error() != null) {
      log.warn(
          "kiwi search failed: rpc error code={} message={}",
          response.error().code(),
          abbreviate(response.error().message()));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    ToolResult result = response.result();
    if (result == null) {
      log.warn("kiwi search failed: no result");
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    if (Boolean.TRUE.equals(result.isError())) {
      log.warn("kiwi search failed: tool error={}", abbreviate(text(result.content())));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    SearchResult found = result.structuredContent();
    if (found == null || hasText(found.error())) {
      log.warn(
          "kiwi search failed: search error={}",
          found == null ? "no structuredContent" : abbreviate(found.error()));
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    if (found.itineraries() == null || found.itineraries().isEmpty()) {
      return List.of();
    }
    // 원화로 달라고 했는데 다른 통화가 오면 금액을 바꾸지 않고 실패로 본다.
    if (!Money.KRW.equals(found.currency())) {
      log.warn("kiwi search failed: unexpected currency={}", found.currency());
      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    }
    List<SearchClientResDTO.FlightOffer> offers = new ArrayList<>();
    for (JsonNode node : found.itineraries()) {
      if (offers.size() == MAX_RESULTS) {
        break;
      }
      try {
        offers.add(toOffer(JSON.treeToValue(node, Itinerary.class), adults));
      } catch (DateTimeParseException
          | IllegalArgumentException
          | JacksonException
          | NullPointerException e) {
        log.debug("kiwi itinerary skipped: id={} reason={}", node.path("id"), e.getMessage());
      }
    }
    return offers;
  }

  private static SearchClientResDTO.FlightOffer toOffer(Itinerary itinerary, int adults) {
    if (!hasText(itinerary.id())) {
      throw new IllegalArgumentException("id is missing");
    }
    Double total = itinerary.price();
    if (total == null || !Double.isFinite(total) || total <= 0) {
      throw new IllegalArgumentException("invalid price: " + total);
    }
    SearchClientResDTO.FlightSlice outbound = toSlice(itinerary.outbound());
    SearchClientResDTO.FlightSlice inbound = toSlice(itinerary.inbound());
    SearchClientResDTO.FlightSegment first = outbound.segments().getFirst();
    return new SearchClientResDTO.FlightOffer(
        SOURCE,
        itinerary.id(),
        first.carrierCode(),
        first.carrierName() == null ? first.carrierCode() : first.carrierName(),
        // 소수점 아래는 반올림한다(예: 1497086.9996 → 1497087). 이미 전체 인원 합계라 인원수를 곱하지 않는다.
        Money.krw(Math.round(total)),
        null,
        List.of(outbound, inbound),
        checkedBags(itinerary.baggage(), adults));
  }

  /**
   * 1인 위탁 수하물 개수. Kiwi는 전체 인원 합계를 주므로 인원수로 나눈다(실제로 2명이면 개수가 두 배였다). 정보가 없거나 나누어떨어지지 않으면 모르는 것으로 보고
   * {@code null}.
   */
  static Integer checkedBags(Baggage baggage, int adults) {
    if (baggage == null || baggage.checkedBag() == null || baggage.checkedBag() < 0 || adults < 1) {
      return null;
    }
    int total = baggage.checkedBag();
    return total % adults == 0 ? total / adults : null;
  }

  private static SearchClientResDTO.FlightSlice toSlice(Leg leg) {
    if (leg == null || leg.segments() == null || leg.segments().isEmpty()) {
      throw new IllegalArgumentException("leg has no segments");
    }
    List<SearchClientResDTO.FlightSegment> segments =
        leg.segments().stream().map(KiwiFlightSearchClient::toSegment).toList();
    // 내린 공항에서 다음 편을 타야 한다. 공항을 옮겨야 하는 환승은 짐을 다시 부치고 이동해야 해서 추천하지 않는다.
    for (int i = 1; i < segments.size(); i++) {
      String arrived = segments.get(i - 1).destinationAirport();
      String departs = segments.get(i).originAirport();
      if (!arrived.equals(departs)) {
        throw new IllegalArgumentException(
            "connection changes airport: " + arrived + "→" + departs);
      }
    }
    Long seconds = leg.durationSeconds();
    return new SearchClientResDTO.FlightSlice(
        segments.getFirst().originAirport(),
        segments.getLast().destinationAirport(),
        segments.getFirst().departingAt(),
        segments.getLast().arrivingAt(),
        seconds == null || seconds <= 0 ? null : Duration.ofSeconds(seconds),
        segments);
  }

  /** 운항 항공사는 주지 않아서 {@code null}로 둔다. 시각은 공항 현지 시각이다. */
  private static SearchClientResDTO.FlightSegment toSegment(Segment segment) {
    String carrier = code(CARRIER, segment.carrier());
    return new SearchClientResDTO.FlightSegment(
        flightNumber(carrier, segment.flightNumber()),
        carrier,
        hasText(segment.carrierName()) ? segment.carrierName() : null,
        null,
        null,
        code(AIRPORT, segment.from()),
        code(AIRPORT, segment.to()),
        LocalDateTime.parse(segment.departureTime()),
        LocalDateTime.parse(segment.arrivalTime()));
  }

  /**
   * 편명 항공사 코드 + 앞의 0을 뗀 번호. Duffel과 같은 모양이라 같은 편을 하나로 합칠 수 있다. {@code "TW0667"}·{@code "667"} →
   * {@code "TW667"}. 앞이 다른 항공사 코드면 버린다.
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

  /** DB 칸(공항 3자, 항공사 3자 이하)에 맞지 않는 코드면 그 항공권을 버린다. */
  private static String code(Pattern pattern, String value) {
    if (value == null || !pattern.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid code: " + value);
    }
    return value;
  }

  private static String text(List<Content> content) {
    if (content == null) {
      return "";
    }
    return String.join(
        " ",
        content.stream()
            .filter(Objects::nonNull)
            .map(Content::text)
            .filter(KiwiFlightSearchClient::hasText)
            .toList());
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  private static String abbreviate(String body) {
    if (body == null) {
      return "";
    }
    return body.length() <= 500 ? body : body.substring(0, 500) + "…";
  }

  // ---- Kiwi 요청 형식(JSON-RPC 2.0) ----

  record RpcRequest(String jsonrpc, int id, String method, ToolCall params) {}

  record ToolCall(String name, SearchArguments arguments) {}

  /** 날짜는 {@code dd/mm/yyyy}. 도시·공항 코드는 그대로 넣는다. 셀프 환승과 공항 변경 환승은 Kiwi 기본값이 허용이라 직접 끈다. */
  record SearchArguments(
      String flyFrom,
      String flyTo,
      String departureDate,
      String returnDate,
      int adults,
      int children,
      int infants,
      String currency,
      String locale,
      String sort,
      @JsonProperty("max_sector_stopovers") int maxSectorStopovers,
      @JsonProperty("allow_self_transfer") boolean allowSelfTransfer,
      @JsonProperty("allow_diff_airport_connection") boolean allowDiffAirportConnection) {}

  // ---- Kiwi 응답 형식(필요한 필드만) ----

  @JsonIgnoreProperties(ignoreUnknown = true)
  record RpcResponse(RpcError error, ToolResult result) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record RpcError(Integer code, String message) {}

  /** MCP 도구 결과. 도구가 실패하면 {@code isError}가 {@code true}이고 이유는 {@code content}에 글로 온다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record ToolResult(
      List<Content> content,
      @JsonProperty("isError") Boolean isError,
      SearchResult structuredContent) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Content(String type, String text) {}

  /** 항공권은 하나씩 읽는다. 하나가 깨져도 나머지는 쓴다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record SearchResult(String currency, List<JsonNode> itineraries, String error) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Itinerary(String id, Double price, Baggage baggage, Leg outbound, Leg inbound) {}

  /** 포함 수하물 개수. 전체 인원 합계다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Baggage(Integer checkedBag) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Leg(Long durationSeconds, List<Segment> segments) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Segment(
      String from,
      String to,
      String departureTime,
      String arrivalTime,
      String carrier,
      String carrierName,
      String flightNumber) {}
}
