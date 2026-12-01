package com.trupass.core.domain.place.client.tavily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Tavily 실제 응답(fixtures/place/tavily_fukuoka.json, 4건만 남김)으로 요청 모양과 매핑을 확인한다. 세 번째 결과의 이미지는 객체
 * 모양({url, description})으로 바꿔 두 모양을 모두 읽는지 본다.
 */
class TavilyPlaceWebSearchClientTest {
  private static final String BASE = "https://tavily.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final TavilyPlaceWebSearchClient client =
      new TavilyPlaceWebSearchClient(builder.build(), "tvly-dummy");

  private static String fixture() throws IOException {
    return new ClassPathResource("fixtures/place/tavily_fukuoka.json")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void Bearer_키와_기본_검색으로_부르고_결과마다_첫_이미지를_썸네일로_쓴다() throws IOException {
    server
        .expect(requestTo(BASE + "/search"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer tvly-dummy"))
        .andExpect(jsonPath("$.query").value("福岡 美術館 おすすめ"))
        .andExpect(jsonPath("$.search_depth").value("basic"))
        .andExpect(jsonPath("$.max_results").value(10))
        .andExpect(jsonPath("$.include_images").value(true))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    List<PlaceClientResDTO.WebDocument> documents =
        client.search(new PlaceClientReqDTO.WebSearch("福岡 美術館 おすすめ", "ja", 10));

    server.verify();
    assertThat(documents)
        .extracting(PlaceClientResDTO.WebDocument::siteName)
        .containsExactly("yokanavi.com", "artne.jp", "fukuoka-kenbi.jp", "instagram.com");
    assertThat(documents.get(1).imageUrl())
        .isEqualTo("https://artne.jp/common/images/facebook_og.png");
    assertThat(documents.get(2).imageUrl())
        .isEqualTo("https://fukuoka-kenbi.jp/bundles/images/og2.jpg");
    assertThat(documents.get(3).imageUrl()).isNull();
    assertThat(documents).allSatisfy(d -> assertThat(d.engine()).isEqualTo("tavily"));
    assertThat(documents.getFirst().snippet()).contains("福岡県立美術館");
  }

  @Test
  void 월_한도_초과_같은_오류는_웹_검색_실패다() {
    server.expect(requestTo(BASE + "/search")).andRespond(withStatus(HttpStatusCode.valueOf(432)));

    assertThatThrownBy(() -> client.search(new PlaceClientReqDTO.WebSearch("福岡", "ja", 10)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.WEB_SEARCH_FAILED));
  }

  @Test
  void 키가_없으면_부르지_않는다() {
    TavilyPlaceWebSearchClient unconfigured = new TavilyPlaceWebSearchClient(builder.build(), " ");

    assertThat(unconfigured.configured()).isFalse();
    assertThatThrownBy(() -> unconfigured.search(new PlaceClientReqDTO.WebSearch("福岡", "ja", 10)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_NOT_CONFIGURED));
  }
}
