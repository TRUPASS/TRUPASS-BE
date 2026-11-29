package com.trupass.core.domain.search.client.myrealtrip;

import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 마이리얼트립 MCP 서버의 도구 호출({@code POST /mcp}, JSON-RPC 2.0 {@code tools/call}). 인증은 없다. 항공·숙소 client가
 * 함께 쓰고, 성공하면 {@code result.structuredContent}를 돌려준다.
 *
 * <p>약관상 상업적으로 쓰려면 서면 허가가 필요해서 기본은 꺼져 있다({@code trupass.search.myrealtrip.enabled}). 개발·데모에서만 켠다.
 *
 * <ul>
 *   <li>{@code Content-Type}은 {@code application/json} 하나만 보낸다. 여러 개면 403이다.
 *   <li>{@code Accept}에 {@code application/json}과 {@code text/event-stream}이 모두 있어야 한다. 하나라도 없으면
 *       406이다.
 *   <li>지금은 JSON 하나로 답하지만 MCP 규격상 SSE({@code data:} 줄)로 올 수도 있어서 둘 다 읽는다.
 * </ul>
 *
 * <p>서버 한도는 도구별 분당 5회이고 모든 사용자가 나눠 쓴다. 그래서 도구마다 최근 1분 호출 수를 세어 {@code requestsPerMinute}에 닿으면 부르지
 * 않고, 429가 오면 {@code retryAfter}초 동안 그 도구를 부르지 않는다. 둘 다 예외 대신 빈 값을 돌려준다. 이 공급사만 건너뛰고 검색은 계속하기 위해서다.
 */
public class MyRealTripMcp {
  private static final Logger log = LoggerFactory.getLogger(MyRealTripMcp.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration WINDOW = Duration.ofMinutes(1);
  private static final long DEFAULT_RETRY_AFTER_SECONDS = 60;
  private static final long MAX_RETRY_AFTER_SECONDS = 3600;
  private static final String DIGITS = "[0-9]{1,9}";

  private final RestClient restClient;
  private final int requestsPerMinute;
  private final Clock clock;
  private final ConcurrentMap<String, ToolWindow> windows = new ConcurrentHashMap<>();

  /**
   * @param restClient base URL({@code https://mcp-servers.myrealtrip.com})과 응답 대기 시간을 정한 client.
   * @param requestsPerMinute 도구 하나를 1분에 부르는 최대 횟수. 서버 한도(5)보다 작게 둔다.
   */
  public MyRealTripMcp(RestClient restClient, int requestsPerMinute, Clock clock) {
    if (requestsPerMinute < 1) {
      throw new IllegalArgumentException(
          "requestsPerMinute must be at least 1: " + requestsPerMinute);
    }
    this.restClient = Objects.requireNonNull(restClient, "restClient");
    this.requestsPerMinute = requestsPerMinute;
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * 도구 하나를 부른다.
   *
   * @param failure 실패했을 때 던질 에러 코드(항공 {@code FLIGHT_SEARCH_FAILED}, 숙소 {@code STAY_SEARCH_FAILED}).
   * @return {@code result.structuredContent}. 호출 한도 때문에 부르지 않았으면 빈 값.
   * @throws GeneralException HTTP 오류·JSON-RPC 오류·도구 오류({@code isError})면 {@code failure}, 연결이 안 되거나
   *     응답이 늦으면 {@code SEARCH_TIMEOUT}.
   */
  public Optional<JsonNode> callTool(
      String tool, Map<String, Object> arguments, BaseErrorCode failure) {
    ToolWindow window = windows.computeIfAbsent(tool, name -> new ToolWindow());
    String skipReason = window.acquire(clock, requestsPerMinute);
    if (skipReason != null) {
      log.warn("myrealtrip {} skipped: {}", tool, skipReason);
      return Optional.empty();
    }
    String body;
    try {
      byte[] raw =
          restClient
              .post()
              .uri("/mcp")
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
              .body(requestBody(tool, arguments))
              .retrieve()
              .body(byte[].class);
      body = raw == null ? "" : new String(raw, StandardCharsets.UTF_8);
    } catch (RestClientResponseException e) {
      String errorBody = e.getResponseBodyAsString(StandardCharsets.UTF_8);
      if (e.getStatusCode().isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS)) {
        long seconds = retryAfterSeconds(errorBody, e.getResponseHeaders());
        window.blockUntil(clock.instant().plusSeconds(seconds));
        log.warn("myrealtrip {} rate limited by server: skipped for {}s", tool, seconds);
        return Optional.empty();
      }
      log.warn(
          "myrealtrip {} failed: status={} body={}",
          tool,
          e.getStatusCode().value(),
          abbreviate(errorBody));
      throw new GeneralException(failure, e);
    } catch (ResourceAccessException e) {
      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT, e);
    } catch (RestClientException | JacksonException e) {
      throw new GeneralException(failure, e);
    }
    return Optional.of(structuredContent(tool, body, failure));
  }

  private static byte[] requestBody(String tool, Map<String, Object> arguments) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("name", tool);
    params.put("arguments", arguments);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", "tools/call");
    body.put("params", params);
    return JSON.writeValueAsBytes(body);
  }

  private static JsonNode structuredContent(String tool, String body, BaseErrorCode failure) {
    JsonNode message;
    try {
      message = parseMessage(body);
    } catch (JacksonException e) {
      log.warn("myrealtrip {} unreadable response: {}", tool, abbreviate(body));
      throw new GeneralException(failure, e);
    }
    if (message == null || !message.isObject()) {
      log.warn("myrealtrip {} unreadable response: {}", tool, abbreviate(body));
      throw new GeneralException(failure);
    }
    JsonNode error = message.path("error");
    if (!error.isMissingNode() && !error.isNull()) {
      log.warn(
          "myrealtrip {} json-rpc error: code={} message={}",
          tool,
          text(error.path("code")),
          abbreviate(text(error.path("message"))));
      throw new GeneralException(failure);
    }
    JsonNode result = message.path("result");
    if (result.path("isError").asBoolean(false)) {
      log.warn("myrealtrip {} tool error: {}", tool, abbreviate(errorText(result)));
      throw new GeneralException(failure);
    }
    JsonNode content = result.path("structuredContent");
    if (!content.isObject()) {
      log.warn("myrealtrip {} response has no structuredContent", tool);
      throw new GeneralException(failure);
    }
    JsonNode success = content.path("success");
    if (success.isBoolean() && !success.booleanValue()) {
      log.warn("myrealtrip {} tool failed: {}", tool, abbreviate(errorText(result)));
      throw new GeneralException(failure);
    }
    return content;
  }

  /**
   * 응답 본문에서 JSON-RPC 메시지 하나를 꺼낸다. JSON이면 그대로 읽고, SSE면 이벤트마다 {@code data:} 줄을 이어 붙여 {@code result}나
   * {@code error}가 있는 첫 메시지를 고른다. 찾지 못하면 {@code null}.
   */
  static JsonNode parseMessage(String body) {
    String text = body == null ? "" : body.strip();
    if (text.isEmpty()) {
      return null;
    }
    if (text.startsWith("{")) {
      return JSON.readTree(text);
    }
    StringBuilder data = new StringBuilder();
    for (String line : text.split("\r\n|\r|\n", -1)) {
      if (line.isEmpty()) {
        JsonNode message = eventMessage(data);
        if (message != null) {
          return message;
        }
        data.setLength(0);
      } else if (line.startsWith("data:")) {
        String value = line.substring("data:".length());
        if (!data.isEmpty()) {
          data.append('\n');
        }
        data.append(value.startsWith(" ") ? value.substring(1) : value);
      }
    }
    return eventMessage(data);
  }

  /** SSE 이벤트 하나의 data. JSON이 아니거나(ping 등) 응답이 아니면 {@code null}. */
  private static JsonNode eventMessage(StringBuilder data) {
    if (data.isEmpty()) {
      return null;
    }
    try {
      JsonNode node = JSON.readTree(data.toString());
      return node != null && (node.has("result") || node.has("error")) ? node : null;
    } catch (JacksonException e) {
      return null;
    }
  }

  /**
   * 429 뒤에 기다릴 초. 본문 {@code retryAfter}, {@code Retry-After} 헤더(초) 순으로 보고 둘 다 없으면 60초다. 1시간을 넘기지
   * 않는다.
   */
  static long retryAfterSeconds(String body, HttpHeaders headers) {
    long seconds = 0;
    if (body != null && !body.isBlank()) {
      try {
        JsonNode retryAfter = JSON.readTree(body).path("retryAfter");
        if (retryAfter.isNumber()) {
          seconds = (long) Math.ceil(retryAfter.asDouble());
        } else if (retryAfter.isString() && retryAfter.stringValue().strip().matches(DIGITS)) {
          seconds = Long.parseLong(retryAfter.stringValue().strip());
        }
      } catch (JacksonException e) {
        // 본문이 JSON이 아니면 헤더를 본다.
      }
    }
    if (seconds <= 0 && headers != null) {
      String header = headers.getFirst(HttpHeaders.RETRY_AFTER);
      if (header != null && header.strip().matches(DIGITS)) {
        seconds = Long.parseLong(header.strip());
      }
    }
    if (seconds <= 0) {
      seconds = DEFAULT_RETRY_AFTER_SECONDS;
    }
    return Math.min(seconds, MAX_RETRY_AFTER_SECONDS);
  }

  /** 도구가 알려 준 오류 문장. {@code structuredContent.error}, 없으면 {@code content[].text}. */
  private static String errorText(JsonNode result) {
    JsonNode error = result.path("structuredContent").path("error");
    if (error.isString()) {
      return error.stringValue();
    }
    for (JsonNode content : result.path("content")) {
      if (content.path("text").isString()) {
        return content.path("text").stringValue();
      }
    }
    return "";
  }

  /** structuredContent의 항목 하나를 record로 바꾼다. 모양이 다르면 {@link JacksonException}. */
  static <T> T convert(JsonNode node, Class<T> type) {
    return JSON.treeToValue(node, type);
  }

  /** 로그용 글자. 문자열이면 그대로, 없으면 빈 문자열, 나머지는 JSON. */
  static String text(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return "";
    }
    return node.isString() ? node.stringValue() : node.toString();
  }

  /** DB 칸보다 긴 글자는 잘라서 끝에 {@code …}를 붙인다. */
  static String truncate(String value, int max) {
    if (value == null || value.length() <= max) {
      return value;
    }
    return value.substring(0, max - 1) + "…";
  }

  static String abbreviate(String text) {
    if (text == null) {
      return "";
    }
    return text.length() <= 500 ? text : text.substring(0, 500) + "…";
  }

  /** 도구 하나의 최근 1분 호출 시각과, 서버가 429로 막은 시각. */
  private static final class ToolWindow {
    private final Deque<Instant> calls = new ArrayDeque<>();
    private Instant blockedUntil = Instant.MIN;

    /**
     * 불러도 되면 호출 시각을 남기고 {@code null}, 아니면 건너뛰는 이유. 시각은 잠금 안에서 읽는다. 잠금을 기다리는 동안 시각이 지나도 실제로 허락한 시각이
     * 남고, 남긴 시각이 순서대로 쌓인다.
     */
    synchronized String acquire(Clock clock, int limit) {
      Instant now = clock.instant();
      if (now.isBefore(blockedUntil)) {
        return "server rate limit until " + blockedUntil;
      }
      Instant windowStart = now.minus(WINDOW);
      calls.removeIf(at -> !at.isAfter(windowStart));
      if (calls.size() >= limit) {
        return "local rate limit " + limit + "/min";
      }
      calls.addLast(now);
      return null;
    }

    synchronized void blockUntil(Instant until) {
      if (until.isAfter(blockedUntil)) {
        blockedUntil = until;
      }
    }
  }
}
