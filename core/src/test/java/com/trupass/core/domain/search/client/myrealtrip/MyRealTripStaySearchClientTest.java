package com.trupass.core.domain.search.client.myrealtrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 마이리얼트립 숙소 검색 실제 응답(fixtures/myrealtrip, 성인 2명 도쿄 2박에서 5곳만 남김)으로 요청 모양과 매핑을 확인한다. 외부 API는 부르지 않는다.
 *
 * <p>fixture에서 바꾼 곳: 1178040은 무료취소 태그를 뺐고, 1640875는 매진 모양(가격 없음)으로, 1490314는 세금 포함 가격을 뺐다.
 */
class MyRealTripStaySearchClientTest {
  private static final String BASE = "https://mcp.test";
  private static final LocalDate CHECKIN = LocalDate.of(2027, 1, 20);
  private static final LocalDate CHECKOUT = LocalDate.of(2027, 1, 22);
  private static final String EMPTY =
      """
      {"result":{"structuredContent":{"stays":[],"pagination":{"currentPage":1,\
      "hasNextPage":false,"totalCount":0}}},"jsonrpc":"2.0","id":1}\
      """;

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MyRealTripStaySearchClient client =
      new MyRealTripStaySearchClient(
          new MyRealTripMcp(
              builder.build(),
              4,
              Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneOffset.UTC)));

  private static SearchClientReqDTO.Stay request(String cityName, String countryCode, int limit) {
    return new SearchClientReqDTO.Stay(cityName, countryCode, CHECKIN, CHECKOUT, 2, 8.0, limit);
  }

  private static String fixture() throws IOException {
    return new ClassPathResource("fixtures/myrealtrip/stays_tokyo.json")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void 도쿄_2박을_한국어_검색어로_요청하고_offer로_매핑한다() throws IOException {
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
        .andExpect(jsonPath("$.params.name").value("searchStays"))
        .andExpect(jsonPath("$.params.arguments.keyword").value("도쿄"))
        .andExpect(jsonPath("$.params.arguments.checkIn").value("2027-01-20"))
        .andExpect(jsonPath("$.params.arguments.checkOut").value("2027-01-22"))
        .andExpect(jsonPath("$.params.arguments.adultCount").value(2))
        .andExpect(jsonPath("$.params.arguments.childCount").value(0))
        .andExpect(jsonPath("$.params.arguments.isDomestic").value(false))
        .andExpect(jsonPath("$.params.arguments.page").value(1))
        .andExpect(jsonPath("$.params.arguments.size").value(20))
        // 리뷰 점수 하한은 서버에 보내지 않고 뒤에서 거른다.
        .andExpect(jsonPath("$.params.arguments.minReviewRating").doesNotExist())
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    List<SearchClientResDTO.StayOffer> offers = client.search(request("Tokyo", "JP", 20));

    server.verify();
    assertThat(client.providerNames()).containsExactly("마이리얼트립");
    // 1640875는 가격이 없어서(매진) 뺀다.
    assertThat(offers)
        .extracting(SearchClientResDTO.StayOffer::hotelId)
        .containsExactly("MRT-5008360", "MRT-1126303", "MRT-1178040", "MRT-1490314");

    // 세금 포함 1박 138,848원 × 2박. 일행 전체 값이라 인원수를 곱하지 않는다.
    assertThat(offers.get(0))
        .isEqualTo(
            new SearchClientResDTO.StayOffer(
                MyRealTripStaySearchClient.SOURCE,
                "MRT-5008360",
                "MRT-5008360-2027-01-20-2027-01-22",
                "신주쿠 워싱턴 호텔 도쿄 메인",
                4,
                8.2,
                4532,
                "신주쿠 · 도쿄",
                null,
                null,
                null,
                null,
                null,
                true,
                true,
                Money.krw(277696),
                "https://dry7pvlp22cox.cloudfront.net/mrt-images-prod/2026/10/23/P5iY/xTMiNYuHkd.png?width=720",
                null));

    // 3.5성급은 3성으로 내린다. 평점 4.7(5점 만점) → 9.4.
    SearchClientResDTO.StayOffer tobu = offers.get(1);
    assertThat(tobu.stars()).isEqualTo(3);
    assertThat(tobu.reviewScore()).isEqualTo(9.4);
    assertThat(tobu.reviewCount()).isEqualTo(2928);
    assertThat(tobu.address()).isEqualTo("스미다 · 도쿄");
    assertThat(tobu.price()).isEqualTo(Money.krw(369198));

    SearchClientResDTO.StayOffer shiodome = offers.get(2);
    assertThat(shiodome.refundable()).isFalse();
    assertThat(shiodome.taxesIncluded()).isTrue();
    assertThat(shiodome.price()).isEqualTo(Money.krw(229088));

    // 세금 포함 가격이 없으면 세금 별도 1박 85,350원 × 2박이고 taxesIncluded=false.
    SearchClientResDTO.StayOffer ariake = offers.get(3);
    assertThat(ariake.taxesIncluded()).isFalse();
    assertThat(ariake.refundable()).isTrue();
    assertThat(ariake.price()).isEqualTo(Money.krw(170700));
  }

  @Test
  void 목록에_없는_도시는_이름_그대로_보내고_한국이면_국내_검색이다() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andExpect(jsonPath("$.params.arguments.keyword").value("Gangneung"))
        .andExpect(jsonPath("$.params.arguments.isDomestic").value(true))
        // 서버가 받는 최대 개수는 100이다.
        .andExpect(jsonPath("$.params.arguments.size").value(100))
        .andRespond(withSuccess(EMPTY, MediaType.APPLICATION_JSON));

    assertThat(client.search(request("Gangneung", "KR", 500))).isEmpty();
    server.verify();
  }

  @Test
  void 도시_영어_이름은_공백과_대소문자를_무시하고_한국어로_바꾼다() {
    assertThat(MyRealTripStaySearchClient.keyword("Tokyo")).isEqualTo("도쿄");
    assertThat(MyRealTripStaySearchClient.keyword("Hong Kong")).isEqualTo("홍콩");
    assertThat(MyRealTripStaySearchClient.keyword("Da Nang")).isEqualTo("다낭");
    assertThat(MyRealTripStaySearchClient.keyword(" SEOUL ")).isEqualTo("서울");
    assertThat(MyRealTripStaySearchClient.keyword(" Kyoto ")).isEqualTo("Kyoto");
  }

  @Test
  void 체크아웃이_체크인보다_늦지_않으면_부르지_않는다() {
    // 기대한 요청이 없어서, 부르면 MockRestServiceServer가 AssertionError를 던진다.
    assertThat(
            client.search(
                new SearchClientReqDTO.Stay("Tokyo", "JP", CHECKIN, CHECKIN, 2, null, 20)))
        .isEmpty();
    server.verify();
  }

  @Test
  void 숙소_목록이_없는_응답은_STAY_SEARCH_FAILED() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"result":{"structuredContent":{"pagination":{"currentPage":1}}},\
                "jsonrpc":"2.0","id":1}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.search(request("Tokyo", "JP", 20)))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    server.verify();
  }

  @Test
  void JSON_RPC_오류는_STAY_SEARCH_FAILED() {
    server
        .expect(requestTo(BASE + "/mcp"))
        .andRespond(
            withSuccess(
                """
                {"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Invalid params"}}\
                """,
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.search(request("Tokyo", "JP", 20)))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
    server.verify();
  }
}
