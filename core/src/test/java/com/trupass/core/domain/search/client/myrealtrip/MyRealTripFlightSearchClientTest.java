package com.trupass.core.domain.search.client.myrealtrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 마이리얼트립 국제선 검색 실제 응답(fixtures/myrealtrip, 항목만 줄임)으로 요청 모양과 매핑을 확인한다. 외부 API는 부르지 않는다.
 *
 * <p>flights_icn_nrt_direct.json은 성인 2명 직항 검색이다. 7C 항목은 출발 시각을 {@code "24:70"}으로 바꿔 둔 깨진 항목이다.
 */
class MyRealTripFlightSearchClientTest {
  private static final String BASE = "https://mcp.test";
  private static final SearchClientReqDTO.Flight DIRECT =
      request(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 24), 0);

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MyRealTripFlightSearchClient client =
      new MyRealTripFlightSearchClient(
          new MyRealTripMcp(
              builder.build(),
              4,
              Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneOffset.UTC)));

  private static SearchClientReqDTO.Flight request(
      LocalDate departure, LocalDate returning, int maxConnections) {
    return new SearchClientReqDTO.Flight(
        "SEL", "TYO", departure, returning, 2, null, null, maxConnections);
  }

  private static String fixture(String name) throws IOException {
    return new ClassPathResource("fixtures/myrealtrip/" + name)
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private static SearchClientResDTO.FlightSegment segment(
      String flightNumber,
      String carrierCode,
      String carrierName,
      String origin,
      String destination,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt) {
    return new SearchClientResDTO.FlightSegment(
        flightNumber,
        carrierCode,
        carrierName,
        null,
        null,
        origin,
        destination,
        departingAt,
        arrivingAt);
  }

  @Test
  void 서울_도쿄_왕복을_인천_나리타로_요청하고_offer로_매핑한다() throws IOException {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(request ->
            assertThat(request.getHeaders().get(HttpHeaders.CONTENT_TYPE))
                .containsExactly("application/json"))
        .andExpect(request ->
            assertThat(request.getHeaders().getAccept())
                .contains(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM))
        .andExpect(jsonPath("$.jsonrpc").value("2.0"))
        .andExpect(jsonPath("$.method").value("tools/call"))
        .andExpect(jsonPath("$.params.name").value("searchInternationalFlights"))
        .andExpect(jsonPath("$.params.arguments.tripType").value("ROUND_TRIP"))
        .andExpect(jsonPath("$.params.arguments.origin").value("ICN"))
        .andExpect(jsonPath("$.params.arguments.destination").value("NRT"))
        .andExpect(jsonPath("$.params.arguments.departDate").value("2027-01-20"))
        .andExpect(jsonPath("$.params.arguments.returnDate").value("2027-01-24"))
        .andExpect(jsonPath("$.params.arguments.passengers.adults").value(2))
        .andExpect(jsonPath("$.params.arguments.passengers.children").value(0))
        .andExpect(jsonPath("$.params.arguments.passengers.infants").value(0))
        .andExpect(jsonPath("$.params.arguments.cabinClass").value("ECONOMY"))
        .andExpect(jsonPath("$.params.arguments.directFlightOnly").value(true))
        .andExpect(jsonPath("$.params.arguments.maxResults").value(50))
        .andExpect(jsonPath("$.params.arguments.preferredAirline").doesNotExist())
        .andRespond(
            withSuccess(fixture("flights_icn_nrt_direct.json"), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.FlightOffer> offers = client.search(DIRECT);

    server.verify();
    assertThat(client.providerNames()).containsExactly("마이리얼트립");
    // 7C는 시각을 읽을 수 없어서 그 항목만 버린다.
    assertThat(offers)
        .extracting(SearchClientResDTO.FlightOffer::ownerCode)
        .containsExactly("RS", "KE", "JL");

    SearchClientResDTO.FlightOffer airSeoul = offers.get(0);
    assertThat(airSeoul.source()).isEqualTo(MyRealTripFlightSearchClient.SOURCE);
    assertThat(airSeoul.offerId()).startsWith("MRT-").hasSize(20);
    assertThat(airSeoul.ownerName()).isEqualTo("에어서울");
    // price.total은 이미 성인 2명 합계라 곱하지 않는다.
    assertThat(airSeoul.price()).isEqualTo(Money.krw(840800));
    assertThat(airSeoul.expiresAt()).isNull();
    assertThat(airSeoul.checkedBags()).isNull();
    assertThat(airSeoul.slices())
        .containsExactly(
            new SearchClientResDTO.FlightSlice(
                "ICN",
                "NRT",
                LocalDateTime.of(2027, 1, 20, 16, 40),
                LocalDateTime.of(2027, 1, 20, 19, 0),
                Duration.ofMinutes(140),
                List.of(
                    segment(
                        "RS267",
                        "RS",
                        "에어서울",
                        "ICN",
                        "NRT",
                        LocalDateTime.of(2027, 1, 20, 16, 40),
                        LocalDateTime.of(2027, 1, 20, 19, 0)))),
            new SearchClientResDTO.FlightSlice(
                "NRT",
                "ICN",
                LocalDateTime.of(2027, 1, 24, 11, 0),
                LocalDateTime.of(2027, 1, 24, 13, 30),
                Duration.ofMinutes(150),
                List.of(
                    segment(
                        "ZE610",
                        "ZE",
                        "이스타항공",
                        "NRT",
                        "ICN",
                        LocalDateTime.of(2027, 1, 24, 11, 0),
                        LocalDateTime.of(2027, 1, 24, 13, 30)))));
    assertThat(airSeoul.slices()).allSatisfy(slice -> assertThat(slice.stops()).isZero());

    SearchClientResDTO.FlightOffer koreanAir = offers.get(1);
    assertThat(koreanAir.price()).isEqualTo(Money.krw(1102800));
    assertThat(koreanAir.slices().get(0).segments().get(0).flightNumber()).isEqualTo("KE701");

    // 일본항공 편명이지만 대한항공이 띄우는 공동운항편. 운항 항공사 이름은 같은 응답의 KE 이름에서 찾는다.
    SearchClientResDTO.FlightOffer japanAirlines = offers.get(2);
    assertThat(japanAirlines.price()).isEqualTo(Money.krw(1291000));
    assertThat(japanAirlines.slices().get(0).segments())
        .containsExactly(
            new SearchClientResDTO.FlightSegment(
                "JL5250",
                "JL",
                "일본항공",
                "KE",
                "대한항공",
                "ICN",
                "NRT",
                LocalDateTime.of(2027, 1, 20, 13, 25),
                LocalDateTime.of(2027, 1, 20, 15, 55)));
    assertThat(japanAirlines.slices().get(1).segments().get(0).flightNumber()).isEqualTo("JL5203");
    assertThat(japanAirlines.slices().get(1).segments().get(0).operatingCarrierCode())
        .isEqualTo("KE");
    assertThat(japanAirlines.displayCarrier())
        .isEqualTo(new SearchClientResDTO.Carrier("KE", "대한항공"));
  }

  @Test
  void 같은_응답이면_offer_id가_같고_offer마다_다르다() throws IOException {
    server
        .expect(ExpectedCount.twice(), requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(fixture("flights_icn_nrt_direct.json"), MediaType.APPLICATION_JSON));

    List<String> first =
        client.search(DIRECT).stream().map(SearchClientResDTO.FlightOffer::offerId).toList();
    List<String> second =
        client.search(DIRECT).stream().map(SearchClientResDTO.FlightOffer::offerId).toList();

    server.verify();
    assertThat(first).hasSize(3).doesNotHaveDuplicates().isEqualTo(second);
  }

  @Test
  void 출발과_도착이_모두_한국이면_부르지_않는다() {
    LocalDate departure = LocalDate.of(2027, 1, 20);
    LocalDate returning = LocalDate.of(2027, 1, 24);

    // 기대한 요청이 없어서, 부르면 MockRestServiceServer가 AssertionError를 던진다.
    assertThat(
            client.search(
                new SearchClientReqDTO.Flight(
                    "SEL", "CJU", departure, returning, 2, null, null, 0)))
        .isEmpty();
    assertThat(
            client.search(
                new SearchClientReqDTO.Flight(
                    "GMP", "PUS", departure, returning, 1, null, null, 1)))
        .isEmpty();
    server.verify();
  }

  @Test
  void 경유가_maxConnections보다_많은_offer는_뺀다() throws IOException {
    String anyStops = fixture("flights_icn_nrt_anystops.json");
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(jsonPath("$.params.arguments.directFlightOnly").value(true))
        .andRespond(withSuccess(anyStops, MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(jsonPath("$.params.arguments.directFlightOnly").value(false))
        .andRespond(withSuccess(anyStops, MediaType.APPLICATION_JSON));
    LocalDate departure = LocalDate.of(2027, 2, 17);
    LocalDate returning = LocalDate.of(2027, 2, 21);

    // 같은 응답이라도 직항만 원하면 1회 경유편(5J)은 여기서 뺀다.
    List<SearchClientResDTO.FlightOffer> direct = client.search(request(departure, returning, 0));
    List<SearchClientResDTO.FlightOffer> oneStop = client.search(request(departure, returning, 1));

    server.verify();
    assertThat(direct).extracting(SearchClientResDTO.FlightOffer::ownerCode).containsExactly("7C");
    assertThat(oneStop)
        .extracting(SearchClientResDTO.FlightOffer::ownerCode)
        .containsExactly("7C", "5J");

    SearchClientResDTO.FlightOffer cebuPacific = oneStop.get(1);
    assertThat(cebuPacific.ownerName()).isEqualTo("세부퍼시픽항공");
    assertThat(cebuPacific.price()).isEqualTo(Money.krw(1591600));
    SearchClientResDTO.FlightSlice outbound = cebuPacific.slices().get(0);
    assertThat(outbound.originAirport()).isEqualTo("ICN");
    assertThat(outbound.destinationAirport()).isEqualTo("NRT");
    assertThat(outbound.departingAt()).isEqualTo(LocalDateTime.of(2027, 2, 17, 6, 40));
    assertThat(outbound.arrivingAt()).isEqualTo(LocalDateTime.of(2027, 2, 17, 17, 45));
    assertThat(outbound.duration()).isEqualTo(Duration.ofMinutes(665));
    assertThat(outbound.stops()).isEqualTo(1);
    assertThat(outbound.segments())
        .containsExactly(
            segment(
                "5J185",
                "5J",
                "세부퍼시픽항공",
                "ICN",
                "MNL",
                LocalDateTime.of(2027, 2, 17, 6, 40),
                LocalDateTime.of(2027, 2, 17, 10, 0)),
            segment(
                "5J5056",
                "5J",
                "세부퍼시픽항공",
                "MNL",
                "NRT",
                LocalDateTime.of(2027, 2, 17, 12, 15),
                LocalDateTime.of(2027, 2, 17, 17, 45)));
    assertThat(cebuPacific.slices().get(1).stops()).isZero();
  }

  @Test
  void 편명은_항공사_코드에_앞자리_0을_뺀_번호를_붙인다() {
    assertThat(MyRealTripFlightSearchClient.flightNumber("RS", "0267")).isEqualTo("RS267");
    assertThat(MyRealTripFlightSearchClient.flightNumber("KE", "KE0701")).isEqualTo("KE701");
    assertThat(MyRealTripFlightSearchClient.flightNumber("7C", "1107")).isEqualTo("7C1107");
    assertThat(MyRealTripFlightSearchClient.flightNumber("ZE", "0000")).isEqualTo("ZE0");
    assertThatThrownBy(() -> MyRealTripFlightSearchClient.flightNumber("KE", "07-01"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 결과가_없으면_빈_목록이다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"result":{"structuredContent":{"success":true,\
                "result":{"summary":{"returned":0},"items":[]}}},"jsonrpc":"2.0","id":1}\
                """,
                MediaType.APPLICATION_JSON));

    assertThat(client.search(DIRECT)).isEmpty();
    server.verify();
  }

  @Test
  void 결과_목록이_없는_응답은_FLIGHT_SEARCH_FAILED() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"result":{"structuredContent":{"success":true}},"jsonrpc":"2.0","id":1}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.search(DIRECT))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void 서버_한도에_걸리면_빈_목록이고_기다리는_동안_부르지_않는다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    """
                    {"error":"Rate limit exceeded","code":"RATE_LIMITED","retryAfter":60}\
                    """));

    assertThat(client.search(DIRECT)).isEmpty();
    assertThat(client.search(DIRECT)).isEmpty();
    server.verify();
  }

  @Test
  void JSON_RPC_오류는_FLIGHT_SEARCH_FAILED() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Invalid params"}}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.search(DIRECT))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    server.verify();
  }
}
