package com.trupass.core.domain.place.client.exa;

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
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Exa 실제 응답(fixtures/place/exa_fukuoka.json, 3건만 남김)으로 요청 모양과 매핑을 확인한다. */
class ExaPlaceWebSearchClientTest {
  private static final String BASE = "https://exa.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final ExaPlaceWebSearchClient client =
      new ExaPlaceWebSearchClient(builder.build(), "exa-dummy", "auto");

  private static String fixture() throws IOException {
    return new ClassPathResource("fixtures/place/exa_fukuoka.json")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void x_api_key와_본문_앞부분만_요청하고_대표_이미지와_작성일을_옮긴다() throws IOException {
    server
        .expect(requestTo(BASE + "/search"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("x-api-key", "exa-dummy"))
        .andExpect(jsonPath("$.query").value("福岡 美術館 おすすめ"))
        .andExpect(jsonPath("$.type").value("auto"))
        .andExpect(jsonPath("$.numResults").value(10))
        .andExpect(jsonPath("$.contents.text.maxCharacters").value(400))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    List<PlaceClientResDTO.WebDocument> documents =
        client.search(new PlaceClientReqDTO.WebSearch("福岡 美術館 おすすめ", "ja", 10));

    server.verify();
    assertThat(documents).hasSize(3);
    PlaceClientResDTO.WebDocument second = documents.get(1);
    assertThat(second.siteName()).isEqualTo("mapple.net");
    assertThat(second.imageUrl()).startsWith("https://www.mapple.net/cms/wp-content/uploads/");
    assertThat(second.publishedAt()).isEqualTo(Instant.parse("2023-10-30T05:40:13Z"));
    // 줄바꿈을 한 칸으로 줄이고 400자까지만 발췌로 쓴다.
    assertThat(second.snippet()).doesNotContain("\n").hasSizeLessThanOrEqualTo(400);
    assertThat(documents.getFirst().publishedAt()).isNull();
  }

  @Test
  void 키_오류는_웹_검색_실패다() {
    server.expect(requestTo(BASE + "/search")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

    assertThatThrownBy(() -> client.search(new PlaceClientReqDTO.WebSearch("福岡", "ja", 10)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.WEB_SEARCH_FAILED));
  }
}
