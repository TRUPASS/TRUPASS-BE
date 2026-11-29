package com.trupass.core.domain.place.client.searxng;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 로컬 SearXNG 실제 응답(fixtures/place/searxng_ueno.json, 결과 3건만 남기고 중복·빈 주소·img_src만 있는 경우를 덧붙임)으로 요청
 * 모양과 매핑을 확인한다.
 */
class SearxngPlaceWebSearchClientTest {
  private static final String BASE = "http://searxng.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final SearxngPlaceWebSearchClient client =
      new SearxngPlaceWebSearchClient(builder.build(), BASE);

  private static String fixture() throws IOException {
    return new ClassPathResource("fixtures/place/searxng_ueno.json")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void JSON_형식과_언어를_붙여_부르고_결과를_근거로_바꾼다() throws IOException {
    String query = "東京 上野 美術館 建築 おすすめ";
    server
        .expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/search?q=")))
        .andExpect(method(HttpMethod.GET))
        .andExpect(request ->
            assertThat(
                    URLDecoder.decode(
                        UriComponentsBuilder.fromUri(request.getURI())
                            .build()
                            .getQueryParams()
                            .getFirst("q"),
                        StandardCharsets.UTF_8))
                .isEqualTo(query))
        .andExpect(queryParam("format", "json"))
        .andExpect(queryParam("language", "ja"))
        .andExpect(queryParam("categories", "general"))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    List<PlaceClientResDTO.WebDocument> documents =
        client.search(new PlaceClientReqDTO.WebSearch(query, "ja", 10));

    server.verify();
    // 같은 주소(중복)와 주소 없는 결과는 뺀다.
    assertThat(documents)
        .extracting(PlaceClientResDTO.WebDocument::url)
        .containsExactly(
            "https://artplaza.geidai.ac.jp/sights/11992/",
            "https://www.elle.com/jp/decor/decor-architecture/g64941640/tokyo-museum-250600/",
            "https://www.nmwa.go.jp/jp/about/building.html",
            "https://www.nmwa.go.jp/jp/about/");
    PlaceClientResDTO.WebDocument first = documents.getFirst();
    assertThat(first.title()).isNotBlank();
    assertThat(first.snippet()).isNotBlank();
    assertThat(first.engine()).isEqualTo("google cse");
    assertThat(first.siteName()).isEqualTo("artplaza.geidai.ac.jp");
    assertThat(first.imageUrl()).startsWith("https://encrypted-tbn0.gstatic.com/");
    // thumbnail이 비면 img_src를 쓴다. 시간대 없는 날짜는 UTC로 본다.
    PlaceClientResDTO.WebDocument last = documents.getLast();
    assertThat(last.imageUrl()).isEqualTo("https://www.nmwa.go.jp/jp/img/og.jpg");
    assertThat(last.publishedAt()).isEqualTo(Instant.parse("2026-11-20T09:00:00Z"));
  }

  @Test
  void 검색어의_중괄호와_더하기를_그대로_보낸다() throws IOException {
    String query = "C++ {beta} 東京";
    server
        .expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/search")))
        .andExpect(request ->
            assertThat(
                    URLDecoder.decode(
                        UriComponentsBuilder.fromUri(request.getURI())
                            .build()
                            .getQueryParams()
                            .getFirst("q"),
                        StandardCharsets.UTF_8))
                .isEqualTo(query))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    assertThat(client.search(new PlaceClientReqDTO.WebSearch(query, "ja", 10))).isNotEmpty();
    server.verify();
  }

  @Test
  void 받을_건수까지만_돌려준다() throws IOException {
    server
        .expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/search")))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    assertThat(client.search(new PlaceClientReqDTO.WebSearch("上野", "ja", 2))).hasSize(2);
  }

  @Test
  void JSON_출력을_켜지_않은_SearXNG의_403은_웹_검색_실패다() {
    server
        .expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/search")))
        .andRespond(withStatus(HttpStatus.FORBIDDEN));

    assertThatThrownBy(() -> client.search(new PlaceClientReqDTO.WebSearch("上野", "ja", 10)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.WEB_SEARCH_FAILED));
  }

  @Test
  void 주소가_없으면_부르지_않고_설정_없음으로_실패한다() {
    SearxngPlaceWebSearchClient unconfigured = new SearxngPlaceWebSearchClient(builder.build(), "");

    assertThat(unconfigured.configured()).isFalse();
    assertThatThrownBy(() -> unconfigured.search(new PlaceClientReqDTO.WebSearch("上野", "ja", 10)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_NOT_CONFIGURED));
  }
}
