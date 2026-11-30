package com.trupass.core.domain.search.client.myrealtrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** 마이리얼트립 MCP 호출의 요청 헤더·본문, 응답 해석(JSON·SSE), 오류 처리, 호출 한도를 확인한다. */
class MyRealTripMcpTest {
  private static final String BASE = "https://mcp.test";
  private static final String STAYS = "searchStays";
  private static final String FLIGHTS = "searchInternationalFlights";
  private static final String OK =
      """
      {"result":{"content":[{"type":"text","text":"{}"}],\
      "structuredContent":{"stays":[],"pagination":{"currentPage":1}}},"jsonrpc":"2.0","id":1}\
      """;
  private static final String RATE_LIMITED =
      """
      {"error":"Rate limit exceeded","code":"RATE_LIMITED","retryAfter":30}\
      """;

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-11-30T00:00:00Z"));
  private final MyRealTripMcp mcp = new MyRealTripMcp(builder.build(), 4, clock);

  private Optional<JsonNode> call(String tool) {
    return mcp.callTool(tool, Map.of("keyword", "도쿄"), SearchErrorCode.STAY_SEARCH_FAILED);
  }

  @Test
  void JSON_RPC_tools_call로_부르고_structuredContent를_돌려준다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(method(HttpMethod.POST))
        // Content-Type은 하나만(여러 개면 403), Accept에는 JSON과 SSE 둘 다(아니면 406).
        .andExpect(request ->
            assertThat(request.getHeaders().get(HttpHeaders.CONTENT_TYPE))
                .containsExactly("application/json"))
        .andExpect(request ->
            assertThat(request.getHeaders().getAccept())
                .contains(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM))
        .andExpect(jsonPath("$.jsonrpc").value("2.0"))
        .andExpect(jsonPath("$.id").value(1))
        .andExpect(jsonPath("$.method").value("tools/call"))
        .andExpect(jsonPath("$.params.name").value(STAYS))
        .andExpect(jsonPath("$.params.arguments.keyword").value("도쿄"))
        .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

    Optional<JsonNode> content = call(STAYS);

    server.verify();
    assertThat(content).isPresent();
    assertThat(content.get().path("stays").isArray()).isTrue();
    assertThat(content.get().path("pagination").path("currentPage").asInt()).isEqualTo(1);
  }

  @Test
  void SSE로_와도_data_줄에서_응답을_꺼낸다() {
    String sse = ": ping\n\nevent: message\ndata: " + OK + "\n\n";
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

    Optional<JsonNode> content = call(STAYS);

    server.verify();
    assertThat(content).isPresent();
    assertThat(content.get().path("stays").isArray()).isTrue();
  }

  @Test
  void 도구별_1분_한도를_넘으면_HTTP를_부르지_않고_빈_값을_돌려준다() {
    server
        .expect(ExpectedCount.times(4), requestTo(BASE + "/mcp"))
        .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));
    for (int i = 0; i < 4; i++) {
      assertThat(call(STAYS)).isPresent();
      clock.advance(Duration.ofSeconds(10));
    }
    // 40초: 1분 안에 5번째. 불렀다면 MockRestServiceServer가 AssertionError를 던진다.
    assertThat(call(STAYS)).isEmpty();
    server.verify();

    // 다른 도구는 따로 센다.
    server.reset();
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(jsonPath("$.params.name").value(FLIGHTS))
        .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));
    assertThat(call(FLIGHTS)).isPresent();
    server.verify();

    // 60초: 첫 호출이 1분 창을 벗어나 한 번 더 부를 수 있다. 바로 다음 호출은 다시 막힌다.
    server.reset();
    server.expect(requestTo(BASE + "/mcp")).andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));
    clock.advance(Duration.ofSeconds(20));
    assertThat(call(STAYS)).isPresent();
    assertThat(call(STAYS)).isEmpty();
    server.verify();
  }

  @Test
  void 서버가_429를_주면_retryAfter초_동안_그_도구를_부르지_않는다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON)
                .body(RATE_LIMITED));
    assertThat(call(STAYS)).isEmpty();
    server.verify();

    server.reset();
    clock.advance(Duration.ofSeconds(29));
    assertThat(call(STAYS)).isEmpty();
    server.verify();

    server.expect(requestTo(BASE + "/mcp")).andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));
    clock.advance(Duration.ofSeconds(1));
    assertThat(call(STAYS)).isPresent();
    server.verify();
  }

  @Test
  void 기다릴_시간은_본문_헤더_기본값_순으로_정한다() {
    HttpHeaders retryAfter15 = new HttpHeaders();
    retryAfter15.set(HttpHeaders.RETRY_AFTER, "15");

    assertThat(MyRealTripMcp.retryAfterSeconds(RATE_LIMITED, retryAfter15)).isEqualTo(30);
    assertThat(MyRealTripMcp.retryAfterSeconds("{\"error\":\"x\"}", retryAfter15)).isEqualTo(15);
    assertThat(MyRealTripMcp.retryAfterSeconds("Too Many Requests", new HttpHeaders()))
        .isEqualTo(60);
    assertThat(MyRealTripMcp.retryAfterSeconds("{\"retryAfter\":0.2}", null)).isEqualTo(1);
    assertThat(MyRealTripMcp.retryAfterSeconds("{\"retryAfter\":86400}", null)).isEqualTo(3600);
  }

  @Test
  void JSON_RPC_오류는_넘겨준_에러_코드로_던진다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"Method not found"}}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> mcp.callTool(FLIGHTS, Map.of(), SearchErrorCode.FLIGHT_SEARCH_FAILED))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void 도구_오류_isError도_실패다() {
    // 필수 인자가 빠졌을 때 실제 응답 모양(오류 문장은 줄임).
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"result":{"content":[{"type":"text","text":"{\\"success\\":false}"}],\
                "structuredContent":{"success":false,"meta":{"status":400},\
                "error":"searchInternationalFlights: required input is missing."},\
                "isError":true},"jsonrpc":"2.0","id":1}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> mcp.callTool(FLIGHTS, Map.of(), SearchErrorCode.FLIGHT_SEARCH_FAILED))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void HTTP_오류는_넘겨준_에러_코드로_던진다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

    assertThatThrownBy(() -> call(STAYS))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void 읽을_수_없는_응답은_실패다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(withSuccess("<html>bad gateway</html>", MediaType.TEXT_HTML));

    assertThatThrownBy(() -> call(STAYS))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void 응답이_늦으면_SEARCH_TIMEOUT() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(withException(new SocketTimeoutException("Read timed out")));

    assertThatThrownBy(() -> call(STAYS))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.SEARCH_TIMEOUT);
    server.verify();
  }

  @Test
  void 한도는_1_이상이어야_한다() {
    RestClient restClient = builder.build();
    assertThatThrownBy(() -> new MyRealTripMcp(restClient, 0, clock))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** 테스트에서 시각을 옮길 수 있는 Clock. */
  static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
