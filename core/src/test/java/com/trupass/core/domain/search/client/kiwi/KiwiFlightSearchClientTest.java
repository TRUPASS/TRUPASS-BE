package com.trupass.core.domain.search.client.kiwi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** Kiwi.com MCP 실제 응답(fixtures/kiwi, 항공권 수만 줄임)을 SSE로 감싸 요청 모양과 매핑을 확인한다. 외부 API는 부르지 않는다. */
class KiwiFlightSearchClientTest {
  private static final String BASE = "https://kiwi.test";
  private static final String SEL_TSA = "fixtures/kiwi/search_sel_tsa_2adults.json";
  private static final String CJU_NRT = "fixtures/kiwi/search_cju_nrt_connection.json";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final KiwiFlightSearchClient client = new KiwiFlightSearchClient(builder.build());

  private static SearchClientReqDTO.Flight request(String origin, String destination, int adults) {
    return new SearchClientReqDTO.Flight(
        origin,
        destination,
        LocalDate.of(2027, 1, 20),
        LocalDate.of(2027, 1, 23),
        adults,
        null,
        null,
        1);
  }

  private static String fixture(String path) throws IOException {
    return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
  }

  /** 실제 서버처럼 JSON을 한 줄로 줄여 SSE 이벤트 하나로 감싼다. 줄 끝은 CRLF다. */
  private static String sse(String json) {
    return "event: message\r\ndata: " + JSON.writeValueAsString(JSON.readTree(json)) + "\r\n\r\n";
  }

  private void respond(String json) {
    server
        .expect(requestTo(BASE + "/"))
        .andRespond(withSuccess(sse(json), MediaType.TEXT_EVENT_STREAM));
  }

  private void assertFails(SearchErrorCode expected) {
    assertThatThrownBy(() -> client.search(request("SEL", "TSA", 1)))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  @Test
  void 도시_코드로_검색해_싼_순서의_항공권을_매핑한다() throws IOException {
    server
        .expect(requestTo(BASE + "/"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(header(HttpHeaders.ACCEPT, "application/json, text/event-stream"))
        .andExpect(jsonPath("$.jsonrpc").value("2.0"))
        .andExpect(jsonPath("$.method").value("tools/call"))
        .andExpect(jsonPath("$.params.name").value("search-flight"))
        .andExpect(jsonPath("$.params.arguments.flyFrom").value("SEL"))
        .andExpect(jsonPath("$.params.arguments.flyTo").value("TSA"))
        .andExpect(jsonPath("$.params.arguments.departureDate").value("20/01/2027"))
        .andExpect(jsonPath("$.params.arguments.returnDate").value("23/01/2027"))
        .andExpect(jsonPath("$.params.arguments.adults").value(2))
        .andExpect(jsonPath("$.params.arguments.children").value(0))
        .andExpect(jsonPath("$.params.arguments.infants").value(0))
        .andExpect(jsonPath("$.params.arguments.currency").value("KRW"))
        .andExpect(jsonPath("$.params.arguments.locale").value("ko"))
        .andExpect(jsonPath("$.params.arguments.sort").value("price"))
        .andExpect(jsonPath("$.params.arguments.max_sector_stopovers").value(1))
        // 셀프 환승과 공항을 바꾸는 환승은 끈다(Kiwi 기본값은 허용).
        .andExpect(jsonPath("$.params.arguments.allow_self_transfer").value(false))
        .andExpect(jsonPath("$.params.arguments.allow_diff_airport_connection").value(false))
        // 출발 시간대는 보내지 않는다(후보 고르기에서 거른다). 항공사 조건도 보내지 않는다.
        .andExpect(jsonPath("$.params.arguments.dtime_from").doesNotExist())
        .andExpect(jsonPath("$.params.arguments.dtime_to").doesNotExist())
        .andExpect(jsonPath("$.params.arguments.select_airlines").doesNotExist())
        .andExpect(jsonPath("$.params.arguments.exclude_airlines").doesNotExist())
        .andRespond(withSuccess(sse(fixture(SEL_TSA)), MediaType.TEXT_EVENT_STREAM));

    SearchClientReqDTO.Flight withWindow =
        new SearchClientReqDTO.Flight(
            "SEL",
            "TSA",
            LocalDate.of(2027, 1, 20),
            LocalDate.of(2027, 1, 23),
            2,
            LocalTime.of(6, 0),
            LocalTime.of(12, 0),
            1);
    List<SearchClientResDTO.FlightOffer> offers = client.search(withWindow);

    server.verify();
    assertThat(offers)
        .extracting(SearchClientResDTO.FlightOffer::ownerCode)
        .containsExactly("TW", "BR", "BR");

    SearchClientResDTO.FlightOffer tway = offers.getFirst();
    assertThat(tway.source()).isEqualTo("KIWI");
    assertThat(tway.offerId()).isEqualTo("255b0ecd51660000aa8af734_0|0ecd255b51690000d9d62e21_0");
    assertThat(tway.ownerName()).isEqualTo("Tway Airlines");
    assertThat(tway.displayCarrier())
        .isEqualTo(new SearchClientResDTO.Carrier("TW", "Tway Airlines"));
    // 2명 합계 1497086.9996원을 반올림한다. 이미 합계라 인원수를 곱하지 않는다.
    assertThat(tway.price()).isEqualTo(Money.krw(1_497_087));
    assertThat(tway.expiresAt()).isNull();
    assertThat(tway.slices()).hasSize(2);
    // 수하물도 2명 합계다. 0개 → 1인 0개, 2개 → 1인 1개.
    assertThat(tway.checkedBags()).isZero();
    assertThat(offers.get(1).checkedBags()).isEqualTo(1);

    SearchClientResDTO.FlightSlice outbound = tway.slices().getFirst();
    assertThat(outbound.originAirport()).isEqualTo("GMP");
    assertThat(outbound.destinationAirport()).isEqualTo("TSA");
    assertThat(outbound.departingAt()).isEqualTo(LocalDateTime.of(2027, 1, 20, 11, 10));
    assertThat(outbound.arrivingAt()).isEqualTo(LocalDateTime.of(2027, 1, 20, 13, 5));
    // 시각은 현지 시각이고 비행시간은 따로 온다(서울 UTC+9, 타이베이 UTC+8).
    assertThat(outbound.duration()).isEqualTo(Duration.ofHours(2).plusMinutes(55));
    assertThat(outbound.stops()).isZero();
    SearchClientResDTO.FlightSegment tw667 = outbound.segments().getFirst();
    assertThat(tw667.flightNumber()).isEqualTo("TW667");
    assertThat(tw667.carrierCode()).isEqualTo("TW");
    assertThat(tw667.carrierName()).isEqualTo("Tway Airlines");
    assertThat(tw667.operatingCarrierCode()).isNull();
    assertThat(tw667.operatingCarrierName()).isNull();
    assertThat(tw667.originAirport()).isEqualTo("GMP");
    assertThat(tw667.destinationAirport()).isEqualTo("TSA");

    // 오는 편은 다른 항공사(이스타)일 수 있다.
    SearchClientResDTO.FlightSlice inbound = tway.slices().get(1);
    assertThat(inbound.originAirport()).isEqualTo("TSA");
    assertThat(inbound.destinationAirport()).isEqualTo("GMP");
    assertThat(inbound.departingAt()).isEqualTo(LocalDateTime.of(2027, 1, 23, 14, 10));
    assertThat(inbound.arrivingAt()).isEqualTo(LocalDateTime.of(2027, 1, 23, 17, 30));
    assertThat(inbound.duration()).isEqualTo(Duration.ofMinutes(140));
    assertThat(inbound.segments())
        .extracting(SearchClientResDTO.FlightSegment::flightNumber)
        .containsExactly("ZE888");

    // SEL 하나로 김포와 인천을 함께 찾는다. 오는 편이 다른 공항(타오위안 → 인천)일 수 있다.
    SearchClientResDTO.FlightOffer eva = offers.get(1);
    assertThat(eva.ownerName()).isEqualTo("EVA Air");
    assertThat(eva.price()).isEqualTo(Money.krw(1_607_598));
    assertThat(eva.slices().get(1).originAirport()).isEqualTo("TPE");
    assertThat(eva.slices().get(1).destinationAirport()).isEqualTo("ICN");
    assertThat(eva.slices().get(1).segments().getFirst().flightNumber()).isEqualTo("BR160");
    assertThat(offers.get(2).price()).isEqualTo(Money.krw(1_700_223));
  }

  @Test
  void 경유편은_구간을_모두_담는다() throws IOException {
    // 실제 응답은 인천에 내려 김포에서 다시 타는 환승이라 거른다. 같은 공항에서 갈아타도록 바꿔 매핑만 본다.
    String sameAirport = fixture(CJU_NRT).replace("\"from\": \"GMP\"", "\"from\": \"ICN\"");
    server
        .expect(requestTo(BASE + "/"))
        .andExpect(jsonPath("$.params.arguments.flyFrom").value("CJU"))
        .andExpect(jsonPath("$.params.arguments.flyTo").value("NRT"))
        .andExpect(jsonPath("$.params.arguments.adults").value(1))
        .andRespond(withSuccess(sse(sameAirport), MediaType.TEXT_EVENT_STREAM));

    List<SearchClientResDTO.FlightOffer> offers = client.search(request("CJU", "NRT", 1));

    assertThat(offers).hasSize(2);
    SearchClientResDTO.FlightOffer first = offers.getFirst();
    assertThat(first.ownerCode()).isEqualTo("KE");
    assertThat(first.ownerName()).isEqualTo("Korean Air");
    assertThat(first.price()).isEqualTo(Money.krw(428_375));
    // 1명이면 수하물 개수가 그대로 1인 개수다.
    assertThat(first.checkedBags()).isZero();
    assertThat(offers.get(1).checkedBags()).isEqualTo(1);
    assertThat(first.slices().getFirst().stops()).isZero();

    SearchClientResDTO.FlightSlice inbound = first.slices().get(1);
    assertThat(inbound.originAirport()).isEqualTo("NRT");
    assertThat(inbound.destinationAirport()).isEqualTo("CJU");
    assertThat(inbound.departingAt()).isEqualTo(LocalDateTime.of(2027, 1, 23, 10, 55));
    assertThat(inbound.arrivingAt()).isEqualTo(LocalDateTime.of(2027, 1, 23, 20, 25));
    assertThat(inbound.duration()).isEqualTo(Duration.ofHours(9).plusMinutes(30));
    assertThat(inbound.stops()).isEqualTo(1);
    assertThat(inbound.segments())
        .extracting(SearchClientResDTO.FlightSegment::flightNumber)
        .containsExactly("ZG43", "WE6503");
    assertThat(inbound.segments())
        .extracting(SearchClientResDTO.FlightSegment::carrierCode)
        .containsExactly("ZG", "WE");
    assertThat(inbound.segments().getFirst().destinationAirport()).isEqualTo("ICN");
    assertThat(inbound.segments().get(1).originAirport()).isEqualTo("ICN");
  }

  @Test
  void 같은_도시_안에서_공항을_바꾸는_환승은_거른다() throws IOException {
    // 첫 여정만 인천에서 갈아타게 바꾼다. 둘째 여정(YP732 인천 도착 → ZE225 김포 출발)은 그대로 둔다.
    respond(fixture(CJU_NRT).replaceFirst("\"from\": \"GMP\"", "\"from\": \"ICN\""));

    assertThat(client.search(request("CJU", "NRT", 1)))
        .extracting(SearchClientResDTO.FlightOffer::price)
        .containsExactly(Money.krw(428_375));
  }

  @Test
  void SSE는_줄_끝과_상관없이_마지막_이벤트의_data를_읽는다() {
    String body =
        ": ping\r\n\r\n"
            + "event: message\r\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\r\n\r\n"
            + "event: message\r\ndata: {\"jsonrpc\":\"2.0\",\r\ndata:\"id\":1}\r\n\r\n";

    assertThat(KiwiFlightSearchClient.lastEventData(body))
        .isEqualTo("{\"jsonrpc\":\"2.0\",\n\"id\":1}");
    assertThat(KiwiFlightSearchClient.lastEventData("data: {\"id\":1}\n\n"))
        .isEqualTo("{\"id\":1}");
    // 마지막 빈 줄 없이 끝나도 읽는다.
    assertThat(KiwiFlightSearchClient.lastEventData("data: {\"id\":2}")).isEqualTo("{\"id\":2}");
    assertThat(KiwiFlightSearchClient.lastEventData("event: message\r\n\r\n")).isNull();
  }

  @Test
  void 응답에_charset이_없어도_UTF_8로_읽는다() throws IOException {
    respond(fixture(SEL_TSA).replace("\"Tway Airlines\"", "\"티웨이항공\""));

    assertThat(client.search(request("SEL", "TSA", 2)).getFirst().ownerName()).isEqualTo("티웨이항공");
  }

  @Test
  void 서버가_JSON으로_답해도_읽는다() throws IOException {
    server
        .expect(requestTo(BASE + "/"))
        .andRespond(withSuccess(fixture(SEL_TSA), MediaType.APPLICATION_JSON));

    assertThat(client.search(request("SEL", "TSA", 2))).hasSize(3);
  }

  @Test
  void 해석할_수_없는_항공권은_버리고_나머지는_돌려준다() throws IOException {
    // 첫 항공권(TW667)의 출발 시각을 깨뜨린다.
    respond(fixture(SEL_TSA).replace("\"2027-01-20T11:10:00\"", "\"20/01/2027 11:10\""));

    assertThat(client.search(request("SEL", "TSA", 2)))
        .extracting(SearchClientResDTO.FlightOffer::ownerCode)
        .containsExactly("BR", "BR");
  }

  @Test
  void 항공권은_최대_15개만_쓴다() throws IOException {
    JsonNode root = JSON.readTree(fixture(SEL_TSA));
    ArrayNode itineraries = (ArrayNode) root.at("/result/structuredContent/itineraries");
    JsonNode cheapest = itineraries.get(0);
    for (int i = 0; i < 17; i++) {
      itineraries.add(cheapest.deepCopy());
    }
    respond(JSON.writeValueAsString(root));

    assertThat(client.search(request("SEL", "TSA", 2))).hasSize(15);
  }

  @Test
  void 항공권이_없으면_빈_목록이다() {
    respond(
        """
        {"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"{}"}],"isError":false,
         "structuredContent":{"query":"SEL → TSA","currency":"KRW","resultsCount":0,
         "itineraries":[],"error":null}}}
        """);

    assertThat(client.search(request("SEL", "TSA", 1))).isEmpty();
    server.verify();
  }

  @Test
  void JSON_RPC_오류면_항공_검색_실패다() {
    respond(
        """
        {"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Invalid request parameters"}}
        """);

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @Test
  void 도구가_isError를_주면_항공_검색_실패다() {
    respond(
        """
        {"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text",
         "text":"Error executing tool search-flight: invalid departureDate"}],"isError":true}}
        """);

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @Test
  void 검색_결과에_error가_있으면_항공_검색_실패다() {
    respond(
        """
        {"jsonrpc":"2.0","id":1,"result":{"content":[],"isError":false,
         "structuredContent":{"query":"SEL → XXX","itineraries":[],"error":"Location not found"}}}
        """);

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @Test
  void 원화가_아닌_금액이_오면_항공_검색_실패다() throws IOException {
    respond(fixture(SEL_TSA).replace("\"currency\": \"KRW\"", "\"currency\": \"EUR\""));

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @Test
  void 본문에_data가_없으면_항공_검색_실패다() {
    server
        .expect(requestTo(BASE + "/"))
        .andRespond(withSuccess("event: message\r\n\r\n", MediaType.TEXT_EVENT_STREAM));

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 406, 500})
  void 서버가_오류_상태를_주면_항공_검색_실패다(int status) {
    server
        .expect(requestTo(BASE + "/"))
        .andRespond(
            withStatus(HttpStatusCode.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    "{\"jsonrpc\":\"2.0\",\"id\":\"server-error\",\"error\":{\"code\":-32600,"
                        + "\"message\":\"Not Acceptable: Client must accept text/event-stream\"}}"));

    assertFails(SearchErrorCode.FLIGHT_SEARCH_FAILED);
  }

  @Test
  void 응답이_늦으면_타임아웃이다() {
    server
        .expect(requestTo(BASE + "/"))
        .andRespond(withException(new SocketTimeoutException("read timed out")));

    assertFails(SearchErrorCode.SEARCH_TIMEOUT);
  }

  @Test
  void 공급사_이름은_Kiwi_com이다() {
    assertThat(client.providerNames()).containsExactly("Kiwi.com");
  }

  @Test
  void 편명은_항공사_코드와_앞의_0을_뗀_번호다() {
    assertThat(KiwiFlightSearchClient.flightNumber("TW", "TW667")).isEqualTo("TW667");
    assertThat(KiwiFlightSearchClient.flightNumber("7C", "7C0305")).isEqualTo("7C305");
    assertThat(KiwiFlightSearchClient.flightNumber("ZG", "43")).isEqualTo("ZG43");
    assertThat(KiwiFlightSearchClient.flightNumber("KE", "KE000")).isEqualTo("KE0");
    // 앞이 다른 항공사 코드면 어느 편인지 알 수 없어서 버린다.
    assertThatThrownBy(() -> KiwiFlightSearchClient.flightNumber("OZ", "NH123"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 위탁_수하물은_인원수로_나눠_1인_개수로_바꾼다() {
    assertThat(KiwiFlightSearchClient.checkedBags(new KiwiFlightSearchClient.Baggage(4), 2))
        .isEqualTo(2);
    // 나누어떨어지지 않거나 정보가 없으면 모른다.
    assertThat(KiwiFlightSearchClient.checkedBags(new KiwiFlightSearchClient.Baggage(3), 2))
        .isNull();
    assertThat(KiwiFlightSearchClient.checkedBags(new KiwiFlightSearchClient.Baggage(null), 1))
        .isNull();
    assertThat(KiwiFlightSearchClient.checkedBags(null, 1)).isNull();
  }
}
