package com.trupass.core.domain.search.client.myrealtrip;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * 마이리얼트립 MCP 숙소 검색({@code searchStays}). 도시 영어 이름을 한국어 검색어로 바꿔 보낸다(Tokyo → 도쿄). 목록에 없는 이름은 그대로 보낸다.
 *
 * <p>약관상 상업적으로 쓰려면 서면 허가가 필요해서 기본은 꺼져 있다({@code trupass.search.myrealtrip.enabled}). 개발·데모에서만 켠다.
 *
 * <p>가격은 {@code "124,312원/박"} 같은 글자로 온다. 1박 요금은 객실 하나가 아니라 일행 전체 값이다(성인 1·2·4명 실측). 세금 포함 가격({@code
 * additionalPrice})이 있으면 그 값 × 박수, 없으면 세금 별도 가격 × 박수에 {@code taxesIncluded=false}다. 가격이 둘 다 없으면
 * 매진이라 뺀다. 좌표·객실·식사·무료 취소 기한은 주지 않는다. 리뷰 점수 하한은 서버에 보내지 않고 뒤에서 거른다.
 */
public class MyRealTripStaySearchClient implements StaySearchClient {
  public static final String SOURCE = "MYREALTRIP";
  static final String TOOL = "searchStays";
  private static final String PROVIDER_NAME = "마이리얼트립";
  private static final String ID_PREFIX = "MRT-";
  private static final int MAX_SIZE = 100;
  private static final int MAX_NAME = 200;
  private static final int MAX_ADDRESS = 300;

  /** {@code CityCatalog} 영어 이름(소문자, 공백·하이픈 뺌) → 마이리얼트립 검색어. */
  private static final Map<String, String> KEYWORDS =
      Map.ofEntries(
          Map.entry("seoul", "서울"),
          Map.entry("busan", "부산"),
          Map.entry("jeju", "제주"),
          Map.entry("osaka", "오사카"),
          Map.entry("tokyo", "도쿄"),
          Map.entry("fukuoka", "후쿠오카"),
          Map.entry("sapporo", "삿포로"),
          Map.entry("nagoya", "나고야"),
          Map.entry("bangkok", "방콕"),
          Map.entry("taipei", "타이베이"),
          Map.entry("hongkong", "홍콩"),
          Map.entry("singapore", "싱가포르"),
          Map.entry("danang", "다낭"));

  private static final Pattern STARS = Pattern.compile("([0-9](?:\\.[0-9])?)성급");
  private static final Pattern NIGHTLY = Pattern.compile("([0-9][0-9,]*)\\s*원\\s*/\\s*박");
  private static final Pattern REVIEW_COUNT = Pattern.compile("\\(?([0-9][0-9,]*)\\)?");
  private static final Pattern GID = Pattern.compile("[0-9A-Za-z_-]{1,60}");
  private static final Logger log = LoggerFactory.getLogger(MyRealTripStaySearchClient.class);

  private final MyRealTripMcp mcp;

  public MyRealTripStaySearchClient(MyRealTripMcp mcp) {
    this.mcp = Objects.requireNonNull(mcp, "mcp");
  }

  @Override
  public List<SearchClientResDTO.StayOffer> search(SearchClientReqDTO.Stay request) {
    if (ChronoUnit.DAYS.between(request.checkin(), request.checkout()) <= 0) {
      return List.of();
    }
    boolean domestic = "KR".equalsIgnoreCase(request.countryCode());
    Optional<JsonNode> content =
        mcp.callTool(TOOL, arguments(request, domestic), SearchErrorCode.STAY_SEARCH_FAILED);
    if (content.isEmpty()) {
      return List.of();
    }
    JsonNode stays = content.get().path("stays");
    if (!stays.isArray()) {
      log.warn("myrealtrip stays: response has no stays");
      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
    }
    return toOffers(stays, request.checkin(), request.checkout(), domestic);
  }

  @Override
  public List<String> providerNames() {
    return List.of(PROVIDER_NAME);
  }

  private static Map<String, Object> arguments(SearchClientReqDTO.Stay request, boolean domestic) {
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("keyword", keyword(request.cityName()));
    arguments.put("checkIn", request.checkin().toString());
    arguments.put("checkOut", request.checkout().toString());
    arguments.put("adultCount", request.adults());
    arguments.put("childCount", 0);
    arguments.put("isDomestic", domestic);
    arguments.put("page", 1);
    arguments.put("size", Math.max(1, Math.min(request.limit(), MAX_SIZE)));
    return arguments;
  }

  /** {@code "Hong Kong"} → {@code 홍콩}. 목록에 없으면 받은 이름 그대로. */
  static String keyword(String cityName) {
    String name = cityName == null ? "" : cityName.strip();
    String key = name.toLowerCase(Locale.ROOT).replaceAll("[\\s-]", "");
    return KEYWORDS.getOrDefault(key, name);
  }

  /** 해석하지 못한 숙소는 버리고 debug 로그만 남긴다. 매진(가격 없음)도 뺀다. */
  static List<SearchClientResDTO.StayOffer> toOffers(
      JsonNode stays, LocalDate checkin, LocalDate checkout, boolean domestic) {
    long nights = ChronoUnit.DAYS.between(checkin, checkout);
    List<SearchClientResDTO.StayOffer> result = new ArrayList<>();
    int skipped = 0;
    int soldOut = 0;
    for (JsonNode node : stays) {
      SearchClientResDTO.StayOffer offer;
      try {
        offer =
            toOffer(MyRealTripMcp.convert(node, Stay.class), checkin, checkout, nights, domestic);
      } catch (JacksonException
          | IllegalArgumentException
          | NullPointerException
          | ArithmeticException e) {
        skipped++;
        log.debug("myrealtrip stay skipped: {}", e.toString());
        continue;
      }
      if (offer == null) {
        soldOut++;
        continue;
      }
      result.add(offer);
    }
    log.debug("myrealtrip stays: mapped={} skipped={} soldOut={}", result.size(), skipped, soldOut);
    return result;
  }

  /** 가격이 없으면(매진) {@code null}. */
  private static SearchClientResDTO.StayOffer toOffer(
      Stay stay, LocalDate checkin, LocalDate checkout, long nights, boolean domestic) {
    String gid = gid(stay.gid());
    if (stay.name() == null || stay.name().isBlank()) {
      throw new IllegalArgumentException("stay name is missing: " + gid);
    }
    Long taxIncluded = taxIncludedNightly(stay.additionalPrice());
    Long nightly = taxIncluded != null ? taxIncluded : nightly(stay.price());
    if (nightly == null) {
      return null;
    }
    if (nightly <= 0) {
      throw new IllegalArgumentException("price must be positive: " + gid);
    }
    List<String> parts = descriptionParts(stay.description());
    return new SearchClientResDTO.StayOffer(
        SOURCE,
        ID_PREFIX + gid,
        ID_PREFIX + gid + "-" + checkin + "-" + checkout,
        MyRealTripMcp.truncate(stay.name().strip(), MAX_NAME),
        stars(parts),
        reviewScore(stay.rating()),
        reviewCount(stay.reviewCount()),
        address(parts, domestic),
        null,
        null,
        null,
        null,
        null,
        refundable(stay.tags()),
        taxIncluded != null,
        Money.krw(Math.multiplyExact(nightly, nights)),
        stay.thumbnailUrl() == null || stay.thumbnailUrl().isBlank()
            ? null
            : stay.thumbnailUrl().strip(),
        null);
  }

  /** 숫자({@code 5008360})나 영숫자 문자열. {@code hotel_id}(64자)에 {@code MRT-}를 붙여 들어가야 한다. */
  private static String gid(JsonNode gid) {
    if (gid != null && gid.isIntegralNumber()) {
      return gid.numberValue().toString();
    }
    if (gid != null && gid.isString() && GID.matcher(gid.stringValue().strip()).matches()) {
      return gid.stringValue().strip();
    }
    throw new IllegalArgumentException("invalid gid: " + MyRealTripMcp.text(gid));
  }

  /** {@code "세금포함 138,848원/박"} → 138848. 세금 포함 표시가 없거나 읽지 못하면 {@code null}. */
  private static Long taxIncludedNightly(String additionalPrice) {
    if (additionalPrice == null || !additionalPrice.replaceAll("\\s", "").contains("세금포함")) {
      return null;
    }
    return nightly(additionalPrice);
  }

  /** {@code "124,312원/박"} → 124312. 읽지 못하면 {@code null}. */
  private static Long nightly(String price) {
    if (price == null) {
      return null;
    }
    Matcher matcher = NIGHTLY.matcher(price);
    if (!matcher.find()) {
      return null;
    }
    String digits = matcher.group(1).replace(",", "");
    if (digits.length() > 15) {
      throw new IllegalArgumentException("price is too large: " + price);
    }
    return Long.parseLong(digits);
  }

  /** {@code "4성급 · 호텔 · 신주쿠 · 도쿄 · 일본"}을 {@code ·}로 나눈다. */
  private static List<String> descriptionParts(String description) {
    if (description == null) {
      return List.of();
    }
    return Arrays.stream(description.split("·"))
        .map(String::strip)
        .filter(s -> !s.isEmpty())
        .toList();
  }

  /** {@code 4성급} → 4, {@code 3.5성급} → 3. 없거나 1–5 밖이면 {@code null}. */
  private static Integer stars(List<String> parts) {
    for (String part : parts) {
      Matcher matcher = STARS.matcher(part);
      if (matcher.matches()) {
        int stars = (int) Math.floor(Double.parseDouble(matcher.group(1)));
        return stars >= 1 && stars <= 5 ? stars : null;
      }
    }
    return null;
  }

  /**
   * 설명에서 성급과 숙소 유형(첫 칸)을 뺀 지역 부분. 해외는 마지막 칸(나라)도 뺀다. {@code "4성급 · 호텔 · 신주쿠 · 도쿄 · 일본"} → {@code
   * "신주쿠 · 도쿄"}. 국내는 나라가 붙어 올 때만 뺀다.
   */
  private static String address(List<String> parts, boolean domestic) {
    List<String> area =
        new ArrayList<>(parts.stream().filter(part -> !STARS.matcher(part).matches()).toList());
    if (area.size() >= 2) {
      area.removeFirst();
    }
    if (area.size() >= 2
        && (!domestic || "대한민국".equals(area.getLast()) || "한국".equals(area.getLast()))) {
      area.removeLast();
    }
    return area.isEmpty() ? null : MyRealTripMcp.truncate(String.join(" · ", area), MAX_ADDRESS);
  }

  /** 5점 만점 평점을 10점 만점으로. 0이나 없으면 리뷰가 없는 것이라 {@code null}. */
  private static Double reviewScore(Double rating) {
    if (rating == null || rating.isNaN() || rating <= 0) {
      return null;
    }
    return Math.min(10.0, Math.round(rating * 20) / 10.0);
  }

  /** {@code "(4,532)"} → 4532. 읽지 못하면 {@code null}. */
  private static Integer reviewCount(String reviewCount) {
    if (reviewCount == null) {
      return null;
    }
    Matcher matcher = REVIEW_COUNT.matcher(reviewCount.strip());
    if (!matcher.matches()) {
      return null;
    }
    String digits = matcher.group(1).replace(",", "");
    return digits.length() > 9 ? null : Integer.valueOf(digits);
  }

  private static boolean refundable(List<String> tags) {
    return tags != null
        && tags.stream()
            .filter(Objects::nonNull)
            .anyMatch(tag -> tag.replaceAll("\\s", "").contains("무료취소"));
  }

  // ---- 마이리얼트립 응답 형식(필요한 필드만) ----

  /**
   * 숙소 하나. {@code price}·{@code additionalPrice}는 일행 전체 1박 요금 글자이고 매진이면 {@code null}이다. {@code
   * rating}은 5점 만점이다.
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Stay(
      JsonNode gid,
      String name,
      String description,
      String price,
      String additionalPrice,
      Double rating,
      String reviewCount,
      List<String> tags,
      String thumbnailUrl) {}
}
