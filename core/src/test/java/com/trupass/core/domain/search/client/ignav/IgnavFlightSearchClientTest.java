package com.trupass.core.domain.search.client.ignav;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Ignav 문서 예시 응답과 그 예시를 고친 합성 데이터로 요청 모양·매핑·오류 처리를 확인한다. synthetic이 붙은 픽스처, 테스트 안에서 고친 항공권,
 * invalid_airport_code(origin) 외의 오류 본문은 문서 형식을 따른 합성이다. live가 붙은 픽스처는 2026-12 실제 응답(ICN→NRT, 성인
 * 2명)에서 항공권 세 개만 남기고 줄인 것이다.
 */
class IgnavFlightSearchClientTest {
  private static final String BASE = "https://ignav.test/api";
  private static final String URL = BASE + "/fares/round-trip";
  private static final String KEY = "test-ignav-key";
  private static final String DOCS = "fixtures/ignav/round_trip_sfo_lhr.json";
  private static final String KRW_SYNTHETIC =
      "fixtures/ignav/round_trip_sfo_lhr_krw_synthetic.json";
  private static final String KRW_LIVE = "fixtures/ignav/round_trip_icn_nrt_krw_live.json";
  private static final String DOCS_ID = "a1b2c3d4e5f6789012345678abcdef01";
  private static final String EMPTY = "{\"itineraries\":[]}";
  private static final String ORIGIN_REJECTED =
      "{\"error\":{\"type\":\"invalid_request\",\"code\":\"invalid_airport_code\",\"message\":\"origin"
          + " must be a supported 3-letter airport or metro IATA code.\",\"field\":\"origin\"}}";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final IgnavFlightSearchClient client =
      new IgnavFlightSearchClient(builder.build(), KEY, Set.of("USD"));

  private static SearchClientReqDTO.Flight request(String origin, String destination, int adults) {
    return request(origin, destination, adults, 1);
  }

  private static SearchClientReqDTO.Flight request(
      String origin, String destination, int adults, int maxConnections) {
    return new SearchClientReqDTO.Flight(
        origin,
        destination,
        LocalDate.of(2026, 12, 30),
        LocalDate.of(2027, 1, 6),
        adults,
        null,
        null,
        maxConnections,
        true);
  }

  private static String fixture(String path) {
    try {
      return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 문서 예시 항공권 하나의 사본. 고쳐서 합성 항공권을 만든다. */
  private static ObjectNode docsItinerary() {
    return (ObjectNode) JSON.readTree(fixture(DOCS)).get("itineraries").get(0).deepCopy();
  }

  /** 문서 예시 응답의 항공권 목록만 바꾼 본문. */
  private static String body(List<? extends JsonNode> itineraries) {
    ObjectNode root = (ObjectNode) JSON.readTree(fixture(DOCS));
    ArrayNode array = root.putArray("itineraries");
    itineraries.forEach(array::add);
    return JSON.writeValueAsString(root);
  }

  private static ObjectNode segment(
      String carrier, String number, String from, String to, String departs, String arrives) {
    ObjectNode segment = JSON.createObjectNode();
    segment.put("marketing_carrier_code", carrier);
    segment.put("flight_number", number);
    segment.put("departure_airport", from);
    segment.put("departure_time_local", departs);
    segment.put("arrival_airport", to);
    segment.put("arrival_time_local", arrives);
    segment.put("duration_minutes", 300);
    return segment;
  }

  /** 가는 편 구간을 바꾼 항공권. 오는 편은 문서 예시 그대로다. */
  private static ObjectNode withOutbound(String id, String carrier, ObjectNode... segments) {
    ObjectNode itinerary = docsItinerary();
    itinerary.put("ignav_id", id);
    ObjectNode outbound = (ObjectNode) itinerary.get("outbound");
    outbound.put("carrier", carrier);
    ArrayNode array = outbound.putArray("segments");
    for (ObjectNode segment : segments) {
      array.add(segment);
    }
    return itinerary;
  }

  /** 1회 경유 가는 편(SFO→JFK→LHR). */
  private static ObjectNode oneStop(String id) {
    return withOutbound(
        id,
        "British Airways",
        segment("BA", "100", "SFO", "JFK", "2026-12-30T08:00:00", "2026-12-30T16:30:00"),
        segment("BA", "178", "JFK", "LHR", "2026-12-30T19:00:00", "2026-12-31T07:00:00"));
  }

  private static ObjectNode priced(ObjectNode itinerary, String id, String amount, String cur) {
    itinerary.put("ignav_id", id);
    ObjectNode price = (ObjectNode) itinerary.get("price");
    price.put("amount", new java.math.BigDecimal(amount));
    price.put("currency", cur);
    return itinerary;
  }

  private static String error(String code, String field) {
    ObjectNode error = JSON.createObjectNode();
    error.put("type", "x");
    error.put("code", code);
    error.put("message", "synthetic");
    error.put("field", field);
    ObjectNode root = JSON.createObjectNode();
    root.set("error", error);
    return JSON.writeValueAsString(root);
  }

  private ResponseActions expectFares(ExpectedCount count, String origin, String destination) {
    return server
        .expect(count, requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(jsonPath("$.origin").value(origin))
        .andExpect(jsonPath("$.destination").value(destination));
  }

  private ResponseActions expectFares(String origin, String destination) {
    return expectFares(once(), origin, destination);
  }

  private static void assertFails(ThrowingCallable call, SearchErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  private List<SearchClientResDTO.FlightOffer> searchWith(String body) {
    server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    List<SearchClientResDTO.FlightOffer> offers = client.search(request("SFO", "LHR", 1));
    server.verify();
    return offers;
  }

  @Test
  void 왕복_운임을_한국_시장으로_요청하고_문서_예시를_항공권으로_바꾼다() {
    server
        .expect(requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Api-Key", KEY))
        .andExpect(
            content()
                .json(
                    "{\"origin\":\"SFO\",\"destination\":\"LHR\",\"departure_date\":\"2026-12-30\","
                        + "\"return_date\":\"2027-01-06\",\"adults\":1,\"cabin_class\":\"economy\","
                        + "\"max_stops\":1,\"market\":\"KR\"}",
                    JsonCompareMode.STRICT))
        .andRespond(withSuccess(fixture(DOCS), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.FlightOffer> offers = client.search(request("SFO", "LHR", 1));

    server.verify();
    assertThat(offers).hasSize(1);
    SearchClientResDTO.FlightOffer offer = offers.getFirst();
    assertThat(offer.source()).isEqualTo("IGNAV");
    assertThat(offer.offerId()).isEqualTo(DOCS_ID);
    assertThat(offer.ownerCode()).isEqualTo("BA");
    assertThat(offer.ownerName()).isEqualTo("British Airways");
    assertThat(offer.price()).isEqualTo(new Money(89900, "USD"));
    assertThat(offer.expiresAt()).isNull();
    assertThat(offer.checkedBags()).isNull();

    SearchClientResDTO.FlightSlice outbound = offer.slices().get(0);
    assertThat(outbound.originAirport()).isEqualTo("SFO");
    assertThat(outbound.destinationAirport()).isEqualTo("LHR");
    assertThat(outbound.departingAt()).isEqualTo(LocalDateTime.of(2026, 12, 30, 17, 30));
    assertThat(outbound.arrivingAt()).isEqualTo(LocalDateTime.of(2026, 12, 31, 11, 55));
    assertThat(outbound.duration()).isEqualTo(Duration.ofMinutes(625));
    SearchClientResDTO.FlightSegment out = outbound.segments().getFirst();
    assertThat(out.flightNumber()).isEqualTo("BA286");
    assertThat(out.carrierCode()).isEqualTo("BA");
    assertThat(out.carrierName()).isEqualTo("British Airways");
    assertThat(out.operatingCarrierCode()).isNull();
    assertThat(out.operatingCarrierName()).isNull();

    SearchClientResDTO.FlightSlice inbound = offer.slices().get(1);
    assertThat(inbound.originAirport()).isEqualTo("LHR");
    assertThat(inbound.destinationAirport()).isEqualTo("SFO");
    assertThat(inbound.departingAt()).isEqualTo(LocalDateTime.of(2027, 1, 6, 10, 0));
    assertThat(inbound.arrivingAt()).isEqualTo(LocalDateTime.of(2027, 1, 6, 13, 0));
    assertThat(inbound.duration()).isEqualTo(Duration.ofMinutes(660));
    SearchClientResDTO.FlightSegment in = inbound.segments().getFirst();
    assertThat(in.flightNumber()).isEqualTo("BA287");
    assertThat(in.operatingCarrierCode()).isNull();
    assertThat(in.operatingCarrierName()).isNull();
  }

  @Test
  void 원화_가격은_원_단위로_반올림하고_위탁_수하물은_1인_기준_그대로_쓴다() {
    IgnavFlightSearchClient krwOnly = new IgnavFlightSearchClient(builder.build(), KEY, Set.of());
    server
        .expect(requestTo(URL))
        .andRespond(withSuccess(fixture(KRW_SYNTHETIC), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.FlightOffer> offers = krwOnly.search(request("SFO", "LHR", 1));

    server.verify();
    assertThat(offers).hasSize(1);
    assertThat(offers.getFirst().price()).isEqualTo(new Money(1258601, "KRW"));
    assertThat(offers.getFirst().checkedBags()).isEqualTo(1);
  }

  @Test
  void 가격은_일행_전체_합계로_보고_인원수를_곱하지_않는다() {
    server
        .expect(requestTo(URL))
        .andExpect(jsonPath("$.adults").value(2))
        .andRespond(withSuccess(fixture(DOCS), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.FlightOffer> offers = client.search(request("SFO", "LHR", 2));

    server.verify();
    assertThat(offers.getFirst().price()).isEqualTo(new Money(89900, "USD"));
  }

  @Test
  void 실제_원화_응답을_직항_먼저_싼_순으로_바꾼다() {
    // 2026-12 실제 응답(ICN→NRT, 성인 2명). 가격은 일행 전체 합계다.
    IgnavFlightSearchClient krwOnly = new IgnavFlightSearchClient(builder.build(), KEY, Set.of());
    expectFares("ICN", "NRT")
        .andRespond(withSuccess(fixture(KRW_LIVE), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.FlightOffer> offers = krwOnly.search(request("SEL", "TYO", 2));

    server.verify();
    assertThat(offers).hasSize(3);
    assertThat(offers)
        .extracting(SearchClientResDTO.FlightOffer::price)
        .containsExactly(Money.krw(1_069_200), Money.krw(1_069_200), Money.krw(1_599_200));
    SearchClientResDTO.FlightOffer first = offers.getFirst();
    assertThat(first.offerId()).isEqualTo("a46836d818ef5eedb10470b3c2e198e3");
    assertThat(first.ownerCode()).isEqualTo("KE");
    assertThat(first.ownerName()).isEqualTo("대한항공");
    assertThat(first.checkedBags()).isEqualTo(1);
    assertThat(first.slices().getFirst().segments().getFirst().flightNumber()).isEqualTo("KE715");
    // 일본항공은 오는 편이 나고야(NGO) 1회 경유라 직항 둘 뒤에 온다.
    SearchClientResDTO.FlightOffer connecting = offers.getLast();
    assertThat(connecting.ownerCode()).isEqualTo("JL");
    assertThat(connecting.slices().get(1).segments()).hasSize(2);
  }

  @Test
  void 공항이_여럿인_도시는_처음부터_대표_공항으로_묻는다() {
    expectFares("ICN", "NRT").andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));
    expectFares("KIX", "BKK").andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    assertThat(client.search(request("SEL", "TYO", 1))).isEmpty();
    assertThat(client.search(request("OSA", "BKK", 1))).isEmpty();

    server.verify();
  }

  @Test
  void 공항이_하나뿐인_도시는_그_공항_코드로_보낸다() {
    expectFares("PUS", "CTS").andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));
    expectFares("ICN", "DAD").andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    client.search(request("PUS", "SPK", 1));
    client.search(request("ICN", "DAD", 1));

    server.verify();
  }

  @Test
  void 공항_코드를_거절당하면_다시_부르지_않고_항공_검색_실패다() {
    expectFares("ICN", "NRT")
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ORIGIN_REJECTED));

    assertFails(
        () -> client.search(request("SEL", "TYO", 1)), SearchErrorCode.FLIGHT_SEARCH_FAILED);

    server.verify();
  }

  @ParameterizedTest
  @CsvSource({"0, 0", "1, 1", "2, 2", "3,", "-1, 0"})
  void 경유_제한은_0회에서_2회까지만_보낸다(int maxConnections, Integer maxStops) {
    ResponseActions actions = server.expect(requestTo(URL));
    if (maxStops == null) {
      actions.andExpect(jsonPath("$.max_stops").doesNotExist());
    } else {
      actions.andExpect(jsonPath("$.max_stops").value(maxStops));
    }
    actions.andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    client.search(request("SFO", "LHR", 1, maxConnections));

    server.verify();
  }

  @Test
  void 경유가_조건보다_많은_항공권은_뺀다() {
    ObjectNode twoStops =
        withOutbound(
            "two-stops",
            "British Airways",
            segment("BA", "100", "SFO", "JFK", "2026-12-30T08:00:00", "2026-12-30T16:30:00"),
            segment("BA", "200", "JFK", "BOS", "2026-12-30T18:00:00", "2026-12-30T19:30:00"),
            segment("BA", "300", "BOS", "LHR", "2026-12-30T21:00:00", "2026-12-31T08:00:00"));

    List<SearchClientResDTO.FlightOffer> offers =
        searchWith(body(List.of(twoStops, docsItinerary())));

    assertThat(offers).extracting(SearchClientResDTO.FlightOffer::offerId).containsExactly(DOCS_ID);
  }

  @Test
  void 환승하며_공항이_바뀌는_항공권은_뺀다() {
    ObjectNode airportChange =
        withOutbound(
            "airport-change",
            "British Airways",
            segment("BA", "100", "SFO", "JFK", "2026-12-30T08:00:00", "2026-12-30T16:30:00"),
            segment("BA", "178", "LGA", "LHR", "2026-12-30T19:00:00", "2026-12-31T07:00:00"));

    assertThat(searchWith(body(List.of(airportChange)))).isEmpty();
  }

  @Test
  void 읽을_수_없는_항공권만_버리고_나머지는_돌려준다() {
    List<ObjectNode> broken = new ArrayList<>();
    ObjectNode noOutbound = docsItinerary();
    noOutbound.remove("outbound");
    broken.add(noOutbound);
    ObjectNode nullFlightNumber = docsItinerary();
    ((ObjectNode) nullFlightNumber.get("outbound").get("segments").get(0)).putNull("flight_number");
    broken.add(nullFlightNumber);
    ObjectNode badTime = docsItinerary();
    ((ObjectNode) badTime.get("outbound").get("segments").get(0)).put("departure_time_local", "x");
    broken.add(badTime);
    ObjectNode badCarrier = docsItinerary();
    ((ObjectNode) badCarrier.get("outbound").get("segments").get(0))
        .put("marketing_carrier_code", "B@");
    broken.add(badCarrier);
    ObjectNode noInbound = docsItinerary();
    noInbound.remove("inbound");
    broken.add(noInbound);
    ObjectNode zeroPrice = docsItinerary();
    ((ObjectNode) zeroPrice.get("price")).put("amount", 0);
    broken.add(zeroPrice);
    for (int i = 0; i < broken.size(); i++) {
      broken.get(i).put("ignav_id", "broken-" + i);
    }
    List<ObjectNode> all = new ArrayList<>(broken);
    all.add(docsItinerary());

    List<SearchClientResDTO.FlightOffer> offers = searchWith(body(all));

    assertThat(offers).extracting(SearchClientResDTO.FlightOffer::offerId).containsExactly(DOCS_ID);
  }

  @Test
  void 원화로_바꿀_수_없는_통화의_항공권은_뺀다() {
    List<SearchClientResDTO.FlightOffer> offers =
        searchWith(
            body(
                List.of(
                    priced(docsItinerary(), "jpy", "130000", "JPY"),
                    priced(docsItinerary(), "krw", "1258600", "KRW"),
                    priced(docsItinerary(), "usd", "899", "USD"))));

    assertThat(offers)
        .extracting(SearchClientResDTO.FlightOffer::offerId)
        .containsExactlyInAnyOrder("krw", "usd");
  }

  @Test
  void 구간마다_항공사가_같을_때만_여정의_항공사_이름을_쓴다() {
    ObjectNode mixed =
        withOutbound(
            "mixed",
            "Korean Air, Delta",
            segment("KE", "24", "SFO", "JFK", "2026-12-30T08:00:00", "2026-12-30T16:30:00"),
            segment("DL", "1", "JFK", "LHR", "2026-12-30T19:00:00", "2026-12-31T07:00:00"));

    List<SearchClientResDTO.FlightOffer> offers = searchWith(body(List.of(mixed)));

    assertThat(offers).hasSize(1);
    SearchClientResDTO.FlightOffer offer = offers.getFirst();
    assertThat(offer.ownerCode()).isEqualTo("KE");
    assertThat(offer.ownerName()).isNull();
    assertThat(offer.slices().get(0).segments())
        .extracting(SearchClientResDTO.FlightSegment::carrierName)
        .containsExactly(null, null);
    assertThat(offer.slices().get(0).segments())
        .extracting(SearchClientResDTO.FlightSegment::flightNumber)
        .containsExactly("KE24", "DL1");
    assertThat(offer.slices().get(1).segments())
        .extracting(SearchClientResDTO.FlightSegment::carrierName)
        .containsExactly("British Airways");
  }

  @Test
  void 결과가_없으면_빈_목록이다() {
    assertThat(searchWith(EMPTY)).isEmpty();
  }

  @Test
  void 검색할_수_없는_날짜면_빈_목록이다() {
    server
        .expect(requestTo(URL))
        .andRespond(
            withStatus(HttpStatus.FAILED_DEPENDENCY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(error("unsupported_search", null)));

    assertThat(client.search(request("SFO", "LHR", 1))).isEmpty();

    server.verify();
  }

  @ParameterizedTest
  @CsvSource({
    "404, route_not_found",
    "400, invalid_request_body",
    "400, departure_date_in_past",
    "403,",
    "429,",
    "500,",
    "503, server_busy"
  })
  void 일시적인_실패는_항공_검색_실패고_다음_검색은_다시_부른다(int status, String code) {
    var response = withStatus(HttpStatus.valueOf(status)).contentType(MediaType.APPLICATION_JSON);
    server
        .expect(times(2), requestTo(URL))
        .andRespond(code == null ? response : response.body(error(code, null)));

    assertFails(
        () -> client.search(request("SFO", "LHR", 1)), SearchErrorCode.FLIGHT_SEARCH_FAILED);
    assertFails(
        () -> client.search(request("SFO", "LHR", 1)), SearchErrorCode.FLIGHT_SEARCH_FAILED);

    server.verify();
    assertThat(client.available()).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "401, invalid_api_key",
    "401, api_key_required",
    "402, billing_required",
    "402, billing_blocked",
    "403, email_not_verified",
    "429, monthly_spend_limit_reached"
  })
  void 키나_결제_문제를_받으면_다시_시작할_때까지_부르지_않는다(int status, String code) {
    server
        .expect(once(), requestTo(URL))
        .andRespond(
            withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body(error(code, null)));

    assertFails(
        () -> client.search(request("SFO", "LHR", 1)), SearchErrorCode.SEARCH_NOT_CONFIGURED);
    assertFails(
        () -> client.search(request("SFO", "LHR", 1)), SearchErrorCode.SEARCH_NOT_CONFIGURED);

    server.verify();
    assertThat(client.available()).isFalse();
  }

  @Test
  void 응답이_늦으면_검색_타임아웃이다() {
    server
        .expect(requestTo(URL))
        .andRespond(withException(new SocketTimeoutException("Read timed out")));

    assertFails(() -> client.search(request("SFO", "LHR", 1)), SearchErrorCode.SEARCH_TIMEOUT);
  }

  @ParameterizedTest
  @ValueSource(strings = {"not json", "{\"itineraries\":null}"})
  void 응답_본문을_읽을_수_없으면_빈_목록이다(String body) {
    assertThat(searchWith(body)).isEmpty();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void 키가_없으면_부르지_않고_설정_오류다(String apiKey) {
    IgnavFlightSearchClient noKey = new IgnavFlightSearchClient(builder.build(), apiKey, Set.of());

    assertFails(
        () -> noKey.search(request("SFO", "LHR", 1)), SearchErrorCode.SEARCH_NOT_CONFIGURED);

    server.verify();
  }

  @Test
  void 진행_화면에는_Ignav로_보인다() {
    assertThat(client.providerNames()).containsExactly("Ignav");
  }

  @Test
  void 편명은_항공사_코드에_앞의_0을_뗀_번호를_붙인다() {
    assertThat(IgnavFlightSearchClient.flightNumber("BA", "286")).isEqualTo("BA286");
    assertThat(IgnavFlightSearchClient.flightNumber("KE", "0703")).isEqualTo("KE703");
    assertThat(IgnavFlightSearchClient.flightNumber("KE", "KE 0703")).isEqualTo("KE703");
    assertThat(IgnavFlightSearchClient.flightNumber("7C", "1101")).isEqualTo("7C1101");
    for (String invalid : new String[] {null, "", "BA-286"}) {
      assertThatThrownBy(() -> IgnavFlightSearchClient.flightNumber("BA", invalid))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void 결과가_많으면_경유가_적고_싼_순서로_200건만_남긴다() {
    // 짝수 번은 직항(1000원대), 홀수 번은 1회 경유(더 싸지만 경유가 많다). 103 + 102 = 205건.
    List<ObjectNode> itineraries = new ArrayList<>();
    for (int i = 0; i < 205; i++) {
      ObjectNode itinerary = i % 2 == 0 ? docsItinerary() : oneStop("x");
      priced(itinerary, "it-" + i, String.valueOf(i % 2 == 0 ? 1000 + i : 500 + i), "USD");
      itineraries.add(itinerary);
    }

    List<SearchClientResDTO.FlightOffer> offers = searchWith(body(itineraries));

    assertThat(offers).hasSize(IgnavFlightSearchClient.MAX_RESULTS);
    assertThat(offers.getFirst().offerId()).isEqualTo("it-0");
    assertThat(offers.getFirst().price()).isEqualTo(new Money(100000, "USD"));
    assertThat(offers)
        .extracting(SearchClientResDTO.FlightOffer::offerId)
        .doesNotContain("it-195", "it-197", "it-199", "it-201", "it-203")
        .contains("it-193", "it-204");
  }

  @Test
  void 조회_시각은_응답의_observed_at을_쓴다() {
    List<SearchClientResDTO.FlightOffer> offers = searchWith(fixture(DOCS));

    assertThat(offers.getFirst().fetchedAt()).isEqualTo(Instant.parse("2026-01-01T12:00:00Z"));
  }
}
