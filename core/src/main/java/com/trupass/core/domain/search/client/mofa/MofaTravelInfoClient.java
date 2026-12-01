package com.trupass.core.domain.search.client.mofa;

import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 외교부 공공데이터(공공데이터포털 {@code 1262000}) 여행경보(15076237)와 입국허가요건(15075345) 목록.
 *
 * <ul>
 *   <li>키는 URI 변수로 넘겨 한 번만 엄격하게 인코딩한다. "Encoding" 탭의 키를 넣어도 먼저 풀어서 두 번 인코딩되지 않는다.
 *   <li>키 파라미터 이름은 문서대로 여행경보가 {@code ServiceKey}, 입국허가요건이 {@code serviceKey}다.
 *   <li>응답은 평평한 봉투({@code data})와 감싼 봉투({@code response.body.items.item}) 둘 다 읽는다. 결과 코드는 숫자로 비교한다
 *       ({@code "00"}과 {@code 0} 모두 성공).
 *   <li>첫 쪽의 {@code totalCount}까지 여러 쪽을 읽고, 덜 오면 실패다.
 *   <li>게이트웨이 오류는 {@code returnType}과 상관없이 XML이라 코드만 뽑아 실패로 알린다.
 *   <li>실패는 모두 {@link TravelInfoClient.Unavailable}이다. 원인을 싣지 않고 키·주소를 담지 않으며, 로그도 남기지 않는다.
 * </ul>
 */
public final class MofaTravelInfoClient implements TravelInfoClient {
  static final int PAGE_SIZE = 300;
  static final int MAX_PAGES = 10;
  static final String ADVISORY_URI =
      "/TravelAlarmService2/getTravelAlarmList2?ServiceKey={key}&returnType=JSON&numOfRows={rows}&pageNo={page}";
  static final String VISA_URI =
      "/EntranceVisaService2/getEntranceVisaList2?serviceKey={key}&returnType=JSON&numOfRows={rows}&pageNo={page}";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern REASON_CODE =
      Pattern.compile("<returnReasonCode>\\s*([^<]{0,40}?)\\s*</returnReasonCode>");
  private static final Pattern AUTH_MSG =
      Pattern.compile("<returnAuthMsg>\\s*([^<]{0,100}?)\\s*</returnAuthMsg>");
  private static final Pattern INTEGER = Pattern.compile("[+-]?\\d{1,9}");

  private final RestClient restClient;
  private final String serviceKey;

  public MofaTravelInfoClient(RestClient restClient, String serviceKey) {
    this.restClient = restClient;
    this.serviceKey = decodedKey(serviceKey);
  }

  @Override
  public boolean configured() {
    return !serviceKey.isBlank();
  }

  @Override
  public List<TravelInfoClientResDTO.AdvisoryRow> advisories() {
    return fetchAll(
        ADVISORY_URI,
        row ->
            new TravelInfoClientResDTO.AdvisoryRow(
                text(row, "country_iso_alp2"),
                text(row, "country_nm"),
                level(row.path("alarm_lvl")),
                text(row, "region_ty"),
                text(row, "remark")));
  }

  @Override
  public List<TravelInfoClientResDTO.VisaRow> entryVisas() {
    return fetchAll(
        VISA_URI,
        row ->
            new TravelInfoClientResDTO.VisaRow(
                text(row, "iso_num"),
                text(row, "country_iso_alp2"),
                text(row, "country_nm"),
                text(row, "gnrl_pspt_visa_cn"),
                text(row, "remark")));
  }

  /**
   * 키 앞뒤 공백을 지우고 {@code %XX}만 푼다. "Encoding" 탭의 키는 "Decoding" 탭의 키가 되고, {@code +}는 그대로 둔다. 잘못된
   * 이스케이프가 있으면 공백만 지운 값을 쓴다.
   */
  static String decodedKey(String raw) {
    if (raw == null) {
      return "";
    }
    String stripped = raw.strip();
    if (stripped.indexOf('%') < 0) {
      return stripped;
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int i = 0;
    while (i < stripped.length()) {
      char c = stripped.charAt(i);
      if (c == '%') {
        if (i + 2 >= stripped.length()) {
          return stripped;
        }
        int high = Character.digit(stripped.charAt(i + 1), 16);
        int low = Character.digit(stripped.charAt(i + 2), 16);
        if (high < 0 || low < 0) {
          return stripped;
        }
        out.write(high * 16 + low);
        i += 3;
      } else {
        int codePoint = stripped.codePointAt(i);
        out.writeBytes(Character.toString(codePoint).getBytes(StandardCharsets.UTF_8));
        i += Character.charCount(codePoint);
      }
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  private <T> List<T> fetchAll(String uriTemplate, Function<JsonNode, T> mapper) {
    Page first = fetchPage(uriTemplate, 1);
    int total = first.totalCount() == null ? first.rows().size() : first.totalCount();
    List<JsonNode> rows = new ArrayList<>(first.rows());
    int pageNo = 1;
    while (rows.size() < total && pageNo < MAX_PAGES) {
      pageNo++;
      Page page = fetchPage(uriTemplate, pageNo);
      if (page.rows().isEmpty()) {
        break;
      }
      rows.addAll(page.rows());
    }
    if (rows.size() < total) {
      throw new Unavailable("incomplete " + rows.size() + "/" + total);
    }
    try {
      return rows.stream().map(mapper).toList();
    } catch (RuntimeException e) {
      throw new Unavailable("unreadable response");
    }
  }

  private Page fetchPage(String uriTemplate, int pageNo) {
    byte[] body;
    try {
      body =
          restClient
              .get()
              .uri(uriTemplate, Map.of("key", serviceKey, "rows", PAGE_SIZE, "page", pageNo))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .body(byte[].class);
    } catch (RestClientResponseException e) {
      String errorBody = e.getResponseBodyAsString(StandardCharsets.UTF_8).strip();
      if (errorBody.startsWith("<") && REASON_CODE.matcher(errorBody).find()) {
        throw gatewayError(errorBody);
      }
      throw new Unavailable("http " + e.getStatusCode().value());
    } catch (ResourceAccessException e) {
      throw new Unavailable("unreachable " + rootCause(e).getClass().getSimpleName());
    } catch (RestClientException e) {
      throw new Unavailable("unreadable response");
    }
    return parse(body);
  }

  private static Page parse(byte[] body) {
    String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
    if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
      text = text.substring(1);
    }
    String trimmed = text.strip();
    if (trimmed.startsWith("<")) {
      throw gatewayError(trimmed);
    }
    JsonNode json;
    try {
      json = JSON.readTree(trimmed);
    } catch (RuntimeException e) {
      throw new Unavailable("unreadable response");
    }
    if (json == null || !json.isObject()) {
      throw new Unavailable("unreadable response");
    }
    boolean wrapped = json.has("response");
    JsonNode root = wrapped ? json.path("response") : json;
    JsonNode codeNode =
        root.path("header").has("resultCode")
            ? root.path("header").path("resultCode")
            : root.path("resultCode");
    Integer code = integer(codeNode);
    if (code == null) {
      throw new Unavailable("unreadable response");
    }
    if (code != 0) {
      throw new Unavailable("provider " + code);
    }
    if (wrapped || root.has("body")) {
      JsonNode bodyNode = root.path("body");
      return new Page(items(bodyNode.path("items")), integer(bodyNode.path("totalCount")));
    }
    JsonNode data = root.path("data");
    List<JsonNode> rows = new ArrayList<>();
    if (data.isArray()) {
      for (int i = 0; i < data.size(); i++) {
        rows.add(data.get(i));
      }
    } else if (data.isObject()) {
      rows.add(data);
    }
    return new Page(rows, integer(root.path("totalCount")));
  }

  /** {@code items.item}은 목록이거나 한 개일 때 객체다. {@code items}가 빈 문자열·null·없음이면 줄이 없다. */
  private static List<JsonNode> items(JsonNode items) {
    List<JsonNode> rows = new ArrayList<>();
    if (!items.isObject()) {
      return rows;
    }
    JsonNode item = items.path("item");
    if (item.isArray()) {
      for (int i = 0; i < item.size(); i++) {
        rows.add(item.get(i));
      }
    } else if (item.isObject()) {
      rows.add(item);
    }
    return rows;
  }

  private static Integer integer(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return null;
    }
    if (node.isIntegralNumber()) {
      return node.asInt();
    }
    if (node.isString()) {
      String value = node.stringValue().strip();
      return INTEGER.matcher(value).matches() ? Integer.parseInt(value) : null;
    }
    return null;
  }

  /** 경보 단계. 비었거나 숫자가 아니면 0이다. */
  private static int level(JsonNode node) {
    Integer value = integer(node);
    return value == null ? 0 : value;
  }

  private static String text(JsonNode row, String field) {
    JsonNode node = row.path(field);
    if (node.isMissingNode() || node.isNull()) {
      return "";
    }
    String value = node.isString() ? node.stringValue() : node.isValueNode() ? node.toString() : "";
    return HtmlUtils.htmlUnescape(value).strip();
  }

  /** 게이트웨이 XML 오류. 상태 코드가 무엇이든(확인되지 않았다) 코드와 메시지만 남긴다. */
  private static Unavailable gatewayError(String xml) {
    return new Unavailable(
        "gateway " + firstGroup(REASON_CODE, xml) + " " + firstGroup(AUTH_MSG, xml));
  }

  private static String firstGroup(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    return matcher.find() ? matcher.group(1) : "unknown";
  }

  private static Throwable rootCause(Throwable e) {
    Throwable cause = e;
    while (cause.getCause() != null && cause.getCause() != cause) {
      cause = cause.getCause();
    }
    return cause;
  }

  private record Page(List<JsonNode> rows, Integer totalCount) {}
}
