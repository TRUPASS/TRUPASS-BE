package com.trupass.core.domain.search.client.serpapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * SerpApi 문서 예시(Google Hotels, Bali)와 그 예시를 원화로 바꾼 합성 데이터로 요청 모양·매핑·오류 처리를 확인한다. synthetic이 붙은 픽스처,
 * 테스트 안에서 고친 숙소, 오류·빈 결과·상세 응답 본문은 모두 합성 데이터다. live가 붙은 픽스처는 2026-12 실제 응답(gl=kr, 도쿄)에서 숙소 세 곳만 남기고
 * 줄인 것이다.
 */
class SerpApiStaySearchClientTest {
  private static final String BASE = "https://serpapi.test";
  private static final String KEY = "test+key/1";
  private static final String USD_DOCS = "fixtures/serpapi/google_hotels_bali_usd.json";
  private static final String KRW_SYNTHETIC =
      "fixtures/serpapi/google_hotels_bali_krw_synthetic.json";
  private static final String KRW_LIVE = "fixtures/serpapi/google_hotels_tokyo_krw_live.json";
  private static final String RIMBA_TOKEN = "ChgI56qezNac0-O6ARoLL20vMDEyc250MTkQAQ";
  private static final String TANADEWA_TOKEN = "ChoI95zfzdSX6cb5ARoNL2cvMTFkeGRtX2RxcRAB";
  private static final String EMPTY =
      "{\"search_metadata\":{\"status\":\"Success\"},\"search_parameters\":{\"currency\":\"KRW\"},\"properties\":[]}";
  private static final String DETAILS =
      "{\"search_metadata\":{\"status\":\"Success\"},\"search_parameters\":{\"currency\":\"KRW\"},"
          + "\"type\":\"hotel\",\"name\":\"RIMBA by AYANA Bali\",\"property_token\":\""
          + RIMBA_TOKEN
          + "\"}";
  private static final String ERROR_200 =
      "{\"search_metadata\":{\"status\":\"Error\"},\"error\":\"Google hasn't returned any results.\"}";
  private static final String RATE_LIMITED =
      "{\"error\":\"Your account has run out of searches.\"}";
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final MutableClock clock = new MutableClock(NOW);
  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final SerpApiStaySearchClient client =
      new SerpApiStaySearchClient(builder.build(), KEY, clock);

  private final Logger logger = (Logger) LoggerFactory.getLogger(SerpApiStaySearchClient.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private Level previousLevel;

  @BeforeEach
  void attachAppender() {
    previousLevel = logger.getLevel();
    logger.setLevel(Level.INFO);
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
    appender.stop();
    logger.setLevel(previousLevel);
  }

  private static SearchClientReqDTO.Stay request() {
    return request(null, 20);
  }

  private static SearchClientReqDTO.Stay request(Double minReviewScore, int limit) {
    return new SearchClientReqDTO.Stay(
        "Bali",
        "ID",
        LocalDate.of(2026, 12, 20),
        LocalDate.of(2026, 12, 22),
        2,
        minReviewScore,
        limit,
        true);
  }

  private static String fixture(String path) {
    try {
      return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 원화 합성 픽스처를 고친 본문. */
  private static String krwBody(Consumer<ArrayNode> edit) {
    ObjectNode root = (ObjectNode) JSON.readTree(fixture(KRW_SYNTHETIC));
    edit.accept((ArrayNode) root.get("properties"));
    return JSON.writeValueAsString(root);
  }

  /** 원화 합성 픽스처의 숙소 하나를 토큰·이름·총액만 바꿔 복사한다. */
  private static ObjectNode copyOf(ArrayNode properties, int index, String token, Object total) {
    ObjectNode copy = (ObjectNode) properties.get(index).deepCopy();
    copy.put("property_token", token);
    copy.put("name", "Hotel " + token);
    setTotal(copy, total);
    return copy;
  }

  private static void setTotal(ObjectNode property, Object total) {
    ObjectNode rate = (ObjectNode) property.get("total_rate");
    if (total == null) {
      rate.remove("extracted_after_taxes_fees");
      rate.remove("extracted_lowest");
    } else if (total instanceof String text) {
      rate.put("extracted_after_taxes_fees", new java.math.BigDecimal(text));
    } else {
      rate.put("extracted_after_taxes_fees", ((Number) total).longValue());
    }
  }

  private void expectSearch(String body) {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
  }

  private static String rawQuery(org.springframework.http.client.ClientHttpRequest request) {
    return request.getURI().getRawQuery();
  }

  private static RequestMatcher rawQuery(Consumer<String> check) {
    return request -> check.accept(rawQuery(request));
  }

  private static RequestMatcher noRating() {
    return request ->
        assertThat(UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams())
            .doesNotContainKey("rating");
  }

  private static List<String> hotelIds(List<SearchClientResDTO.StayOffer> offers) {
    return offers.stream().map(SearchClientResDTO.StayOffer::hotelId).toList();
  }

  private List<String> logLines() {
    return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  @Test
  void 구글_호텔_목록을_원화_총액_offer로_바꾼다() {
    expectSearch(fixture(KRW_SYNTHETIC));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    server.verify();
    // 광고(ads[]) 하나는 빼고, 가격이 있는 숙소 둘
    assertThat(offers).hasSize(2);
    SearchClientResDTO.StayOffer rimba = offers.get(0);
    assertThat(rimba.source()).isEqualTo(SerpApiStaySearchClient.SOURCE);
    assertThat(rimba.hotelId()).isEqualTo("GH-" + RIMBA_TOKEN);
    assertThat(rimba.offerId()).isEqualTo("GH-" + RIMBA_TOKEN + "-2026-12-20-2026-12-22");
    assertThat(rimba.name()).isEqualTo("RIMBA by AYANA Bali");
    assertThat(rimba.price()).isEqualTo(Money.krw(523_600));
    assertThat(rimba.taxesIncluded()).isTrue();
    assertThat(rimba.refundable()).isNull();
    assertThat(rimba.stars()).isEqualTo(5);
    assertThat(rimba.reviewScore()).isEqualTo(9.4);
    assertThat(rimba.reviewCount()).isEqualTo(6589);
    assertThat(rimba.latitude()).isEqualTo(-8.7934334);
    assertThat(rimba.longitude()).isEqualTo(115.13946729999999);
    assertThat(rimba.photoUrl()).startsWith("https://lh3.googleusercontent.com/");
    assertThat(rimba.address()).isNull();
    assertThat(rimba.roomName()).isNull();
    assertThat(rimba.boardType()).isNull();
    assertThat(rimba.boardName()).isNull();
    assertThat(rimba.freeCancelUntil()).isNull();
    // 픽스처의 search_metadata.processed_at이다.
    assertThat(rimba.fetchedAt()).isEqualTo(Instant.parse("2023-11-14T08:54:18Z"));
    SearchClientResDTO.StayOffer tanaDewa = offers.get(1);
    assertThat(tanaDewa.hotelId()).isEqualTo("GH-" + TANADEWA_TOKEN);
    assertThat(tanaDewa.price()).isEqualTo(Money.krw(260_400));
    assertThat(tanaDewa.reviewScore()).isEqualTo(9.6);
    assertThat(tanaDewa.fetchedAt()).isEqualTo(Instant.parse("2023-11-14T08:54:18Z"));
  }

  @Test
  void 검색어와_키는_URI_변수로_한_번만_인코딩한다() {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andExpect(method(HttpMethod.GET))
        .andExpect(
            rawQuery(query -> {
              assertThat(query)
                  .contains(
                      "api_key=test%2Bkey%2F1",
                      "q=Bali%20hotels",
                      "currency=KRW",
                      "gl=kr",
                      "hl=ko",
                      "engine=google_hotels",
                      "check_in_date=2026-12-20",
                      "check_out_date=2026-12-22",
                      "adults=2",
                      "geo_search=true")
                  .doesNotContain("%252B", "no_cache", "async");
            }))
        .andExpect(noRating())
        .andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    client.search(request());

    server.verify();
  }

  @ParameterizedTest
  @CsvSource({"9.5, 9", "8.0, 8", "8.9, 8", "7.2, 7"})
  void 리뷰_점수_하한은_구글_등급으로_내림해서_보낸다(double minReviewScore, int rating) {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andExpect(rawQuery(query -> assertThat(query).contains("rating=" + rating)))
        .andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    client.search(request(minReviewScore, 20));

    server.verify();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(doubles = {6.9, Double.NaN})
  void 리뷰_점수_하한이_없거나_7_미만이면_등급을_보내지_않는다(Double minReviewScore) {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andExpect(noRating())
        .andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    client.search(request(minReviewScore, 20));

    server.verify();
  }

  @Test
  void 리뷰_점수_하한은_여기서_거르지_않는다() {
    expectSearch(
        krwBody(properties -> ((ObjectNode) properties.get(0)).put("overall_rating", 3.0)));

    List<SearchClientResDTO.StayOffer> offers = client.search(request(9.0, 20));

    assertThat(offers).hasSize(2);
    assertThat(offers.get(0).hotelId()).isEqualTo("GH-" + RIMBA_TOKEN);
    assertThat(offers.get(0).reviewScore()).isEqualTo(6.0);
  }

  @Test
  void 광고와_스폰서_숙소는_offer로_만들지_않는다() {
    expectSearch(krwBody(properties -> ((ObjectNode) properties.get(0)).put("sponsored", true)));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    assertThat(hotelIds(offers)).containsExactly("GH-" + TANADEWA_TOKEN);
    // 광고(ads[]) 숙소
    assertThat(offers)
        .extracting(SearchClientResDTO.StayOffer::hotelId)
        .doesNotContain("GH-CgoIidiWh7iY7MVPEAE");
    assertThat(offers)
        .extracting(SearchClientResDTO.StayOffer::name)
        .doesNotContain("Jannata Resort and Spa Ubud");
  }

  @Test
  void 세금_포함_총액이_없거나_0이면_버리고_나머지는_돌려준다() {
    expectSearch(
        krwBody(properties -> {
          ObjectNode negative = copyOf(properties, 0, "NEGATIVE", -1);
          ObjectNode valid = copyOf(properties, 0, "VALID", 300_000);
          ObjectNode noRate = copyOf(properties, 0, "NO_RATE", 1);
          noRate.remove("total_rate");
          ObjectNode noToken = copyOf(properties, 0, "", 300_000);
          setTotal((ObjectNode) properties.get(0), null);
          setTotal((ObjectNode) properties.get(1), 0);
          properties.add(negative);
          properties.add(noRate);
          properties.add(noToken);
          properties.add(valid);
        }));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    assertThat(hotelIds(offers)).containsExactly("GH-VALID");
    assertThat(offers.getFirst().price()).isEqualTo(Money.krw(300_000));
  }

  @Test
  void 원화_응답에_세금_포함_총액이_없으면_최저가를_쓴다() {
    // 2026-12 실제 응답: gl=kr·KRW이면 total_rate에 display_price·lowest만 온다.
    expectSearch(fixture(KRW_LIVE));
    clock.advance(Duration.ofHours(8));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    assertThat(offers)
        .extracting(SearchClientResDTO.StayOffer::price)
        .containsExactly(Money.krw(283_328), Money.krw(470_298), Money.krw(485_936));
    assertThat(offers).allSatisfy(offer -> assertThat(offer.taxesIncluded()).isTrue());
    SearchClientResDTO.StayOffer first = offers.getFirst();
    assertThat(first.name()).isEqualTo("HOTEL MYSTAYS Kamata");
    assertThat(first.stars()).isEqualTo(3);
    assertThat(first.reviewScore()).isEqualTo(8.0);
    assertThat(first.reviewCount()).isEqualTo(707);
    assertThat(first.fetchedAt()).isEqualTo(Instant.parse("2026-12-01T07:05:01.717Z"));
  }

  @Test
  void 세금_포함_총액과_최저가가_다르면_세금_포함_총액을_쓴다() {
    expectSearch(
        krwBody(properties -> {
          ObjectNode rate = (ObjectNode) properties.get(0).get("total_rate");
          rate.put("extracted_after_taxes_fees", 500_000);
          rate.put("extracted_lowest", 400_000);
          ObjectNode lowestOnly = (ObjectNode) properties.get(1).get("total_rate");
          lowestOnly.remove("extracted_after_taxes_fees");
          lowestOnly.put("extracted_lowest", 250_000);
        }));

    assertThat(client.search(request()))
        .extracting(SearchClientResDTO.StayOffer::price)
        .containsExactly(Money.krw(500_000), Money.krw(250_000));
  }

  @Test
  void 원_단위_아래는_반올림한다() {
    expectSearch(
        krwBody(properties -> {
          setTotal((ObjectNode) properties.get(0), "123456.5");
          setTotal((ObjectNode) properties.get(1), "123456.4");
        }));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    assertThat(offers)
        .extracting(SearchClientResDTO.StayOffer::price)
        .containsExactly(Money.krw(123_457), Money.krw(123_456));
  }

  @Test
  void 원화가_아닌_응답은_빈_결과다() {
    expectSearch(fixture(USD_DOCS));

    assertThat(client.search(request())).isEmpty();
    assertThat(logLines()).contains("serpapi currency not KRW: USD");
    assertThat(appender.list)
        .anySatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
  }

  @Test
  void 요청한_개수까지만_돌려준다() {
    expectSearch(krwBody(properties -> properties.add(copyOf(properties, 1, "THIRD", 200_000))));

    List<SearchClientResDTO.StayOffer> offers = client.search(request(null, 2));

    assertThat(hotelIds(offers)).containsExactly("GH-" + RIMBA_TOKEN, "GH-" + TANADEWA_TOKEN);
  }

  @Test
  void 결과가_없으면_HTTP_200이어도_빈_결과다() {
    expectSearch(EMPTY);

    assertThat(client.search(request())).isEmpty();
    assertThat(logLines()).contains("serpapi search empty");
  }

  @Test
  void 숙소_하나의_상세가_오면_빈_결과다() {
    expectSearch(DETAILS);

    assertThat(client.search(request())).isEmpty();
    assertThat(logLines()).contains("serpapi returned a single property; ignored");
  }

  @Test
  void 검색이_실패로_끝난_HTTP_200은_숙소_검색_실패다() {
    expectSearch(ERROR_200);

    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    assertThat(logLines()).contains("serpapi search not successful: status=Error");
  }

  @Test
  void 읽을_수_없는_본문은_빈_결과다() {
    expectSearch("not json");

    assertThat(client.search(request())).isEmpty();
    assertThat(logLines()).contains("serpapi response unreadable");
  }

  @ParameterizedTest
  @CsvSource({
    // 문서 예시 형식
    "'2026-11-30 23:20:05 UTC', 2026-11-30T23:20:05Z",
    // 2026-12 실제 응답 형식(ISO-8601)
    "2026-11-30T23:20:05.123Z, 2026-11-30T23:20:05.123Z"
  })
  void 저장된_결과면_응답의_조회_완료_시각을_쓴다(String processedAt, Instant expected) {
    expectSearch(withProcessedAt(processedAt));

    assertThat(client.search(request()))
        .extracting(SearchClientResDTO.StayOffer::fetchedAt)
        .containsOnly(expected);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "2026/11/30 23:20:05", "2026-12-01 00:00:01 UTC", "2026-12-01T00:00:01Z"})
  void 조회_완료_시각이_없거나_이상하거나_받은_시각보다_뒤면_받은_시각을_쓴다(String processedAt) {
    expectSearch(withProcessedAt(processedAt));

    assertThat(client.search(request()))
        .extracting(SearchClientResDTO.StayOffer::fetchedAt)
        .containsOnly(NOW);
  }

  /** 원화 합성 픽스처의 search_metadata.processed_at을 바꾼다. null이면 지운다. */
  private static String withProcessedAt(String processedAt) {
    ObjectNode root = (ObjectNode) JSON.readTree(fixture(KRW_SYNTHETIC));
    ObjectNode metadata = (ObjectNode) root.get("search_metadata");
    if (processedAt == null) {
      metadata.remove("processed_at");
    } else {
      metadata.put("processed_at", processedAt);
    }
    return JSON.writeValueAsString(root);
  }

  @Test
  void 검색_횟수를_다_쓰면_한_시간_동안_부르지_않는다() {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andRespond(
            withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON)
                .body(RATE_LIMITED));

    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.SEARCH_BUSY);
    assertThat(client.available()).isFalse();
    // 막힌 동안은 부르지 않는다(요청이 더 나가면 MockRestServiceServer가 실패한다)
    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.SEARCH_BUSY);
    clock.advance(Duration.ofMinutes(59));
    assertThat(client.available()).isFalse();
    server.verify();

    server.reset();
    clock.advance(Duration.ofMinutes(1));
    assertThat(client.available()).isTrue();
    expectSearch(EMPTY);
    assertThat(client.search(request())).isEmpty();
    server.verify();
  }

  @Test
  void 키가_틀리면_숙소_검색_실패이고_다음_호출은_막지_않는다() {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"error\":\"Invalid API key.\"}"));
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    assertThat(client.available()).isTrue();
    assertThat(client.search(request())).isEmpty();
    server.verify();
  }

  @Test
  void 서버_오류면_숙소_검색_실패다() {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    assertThat(logLines()).contains("serpapi search failed: status=503");
  }

  @Test
  void 응답이_늦으면_타임아웃이다() {
    server
        .expect(once(), requestTo(startsWith(BASE + "/search.json?")))
        .andRespond(withException(new SocketTimeoutException("Read timed out")));

    assertThatThrownBy(() -> client.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.SEARCH_TIMEOUT);
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void 로그와_예외에_키를_남기지_않는다(CapturedOutput output) {
    List<GeneralException> thrown = new ArrayList<>();
    List<org.springframework.test.web.client.ResponseCreator> responses =
        List.of(
            withStatus(HttpStatus.UNAUTHORIZED).body("{\"error\":\"Invalid API key.\"}"),
            withStatus(HttpStatus.TOO_MANY_REQUESTS).body(RATE_LIMITED),
            withException(new SocketTimeoutException("Read timed out")),
            withSuccess(ERROR_200, MediaType.APPLICATION_JSON));
    for (var response : responses) {
      RestClient.Builder each = RestClient.builder().baseUrl(BASE);
      MockRestServiceServer eachServer = MockRestServiceServer.bindTo(each).build();
      eachServer.expect(once(), requestTo(startsWith(BASE + "/search.json?"))).andRespond(response);
      SerpApiStaySearchClient eachClient = new SerpApiStaySearchClient(each.build(), KEY, clock);
      try {
        eachClient.search(request());
      } catch (GeneralException e) {
        thrown.add(e);
      }
      eachServer.verify();
    }

    assertThat(thrown).hasSize(4);
    for (GeneralException e : thrown) {
      assertThat(e.getCause()).isNull();
      assertThat(String.valueOf(e.getMessage()))
          .doesNotContain("test+key", "test%2Bkey", "api_key=");
      assertThat(e.toString()).doesNotContain("test+key", "test%2Bkey", "api_key=");
    }
    assertThat(logLines()).isNotEmpty();
    assertThat(logLines())
        .allSatisfy(line -> assertThat(line).doesNotContain("test+key", "test%2Bkey", "api_key="));
    assertThat(output.getAll()).doesNotContain("test+key", "test%2Bkey", "api_key=");
  }

  @Test
  void 키가_없으면_부르지_않고_설정_오류다() {
    SerpApiStaySearchClient blank = new SerpApiStaySearchClient(builder.build(), " ", clock);
    SerpApiStaySearchClient missing = new SerpApiStaySearchClient(builder.build(), null, clock);

    assertThatThrownBy(() -> blank.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    assertThatThrownBy(() -> missing.search(request()))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(SearchErrorCode.SEARCH_NOT_CONFIGURED);
    server.verify();
  }

  @Test
  void 도시명이_없거나_날짜가_거꾸로거나_개수가_0이면_부르지_않는다() {
    LocalDate in = LocalDate.of(2026, 12, 20);
    LocalDate out = LocalDate.of(2026, 12, 22);

    assertThat(client.search(new SearchClientReqDTO.Stay(" ", "ID", in, out, 2, null, 20, true)))
        .isEmpty();
    assertThat(client.search(new SearchClientReqDTO.Stay(null, "ID", in, out, 2, null, 20, true)))
        .isEmpty();
    assertThat(client.search(new SearchClientReqDTO.Stay("Bali", "ID", out, in, 2, null, 20, true)))
        .isEmpty();
    assertThat(client.search(new SearchClientReqDTO.Stay("Bali", "ID", in, in, 2, null, 20, true)))
        .isEmpty();
    assertThat(client.search(new SearchClientReqDTO.Stay("Bali", "ID", in, out, 2, null, 0, true)))
        .isEmpty();
    server.verify();
  }

  @Test
  void 진행_화면에_보여_줄_공급사_이름은_Google_Hotels_SerpApi다() {
    assertThat(client.providerNames()).containsExactly("Google Hotels(SerpApi)");
  }

  @Test
  void 긴_숙소_토큰은_해시로_줄여_호텔_id에_넣는다() throws Exception {
    String token = "T".repeat(100);
    expectSearch(
        krwBody(properties -> ((ObjectNode) properties.get(0)).put("property_token", token)));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    byte[] digest =
        MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    String expected = "GH-" + HexFormat.of().formatHex(digest, 0, 16);
    assertThat(offers.getFirst().hotelId()).isEqualTo(expected).matches("GH-[0-9a-f]{32}");
    assertThat(offers.getFirst().offerId()).isEqualTo(expected + "-2026-12-20-2026-12-22");
    // 64자 이하 토큰은 그대로 쓴다
    assertThat(offers.get(1).hotelId()).isEqualTo("GH-" + TANADEWA_TOKEN);
  }

  @Test
  void 평점이_없거나_이상하면_모르는_값으로_둔다() {
    expectSearch(
        krwBody(properties -> {
          ObjectNode noRating = copyOf(properties, 0, "NO_RATING", 100_000);
          noRating.remove("overall_rating");
          noRating.put("extracted_hotel_class", 0);
          ObjectNode zero = copyOf(properties, 0, "ZERO", 100_000);
          zero.put("overall_rating", 0);
          zero.put("extracted_hotel_class", 6);
          ObjectNode seven = copyOf(properties, 0, "SEVEN", 100_000);
          seven.put("overall_rating", 7);
          seven.put("reviews", -1);
          properties.removeAll();
          properties.add(noRating);
          properties.add(zero);
          properties.add(seven);
        }));

    List<SearchClientResDTO.StayOffer> offers = client.search(request());

    assertThat(hotelIds(offers)).containsExactly("GH-NO_RATING", "GH-ZERO", "GH-SEVEN");
    assertThat(offers).allSatisfy(offer -> assertThat(offer.reviewScore()).isNull());
    assertThat(offers.get(0).stars()).isNull();
    assertThat(offers.get(1).stars()).isNull();
    assertThat(offers.get(2).stars()).isEqualTo(5);
    assertThat(offers.get(2).reviewCount()).isNull();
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
