package com.trupass.core.domain.place.client.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 카카오 블로그 검색. 이 환경에서 키가 없어 실제 응답을 받지 못했다. fixtures/place/kakao_blog_sample.json은 Kakao Developers
 * 문서의 응답 형식(meta, documents[title, contents, url, blogname, thumbnail, datetime])대로 만든 예시다.
 */
class KakaoReviewLinkClientTest {
  private static final String BASE = "https://kakao.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final KakaoReviewLinkClient client =
      new KakaoReviewLinkClient(builder.build(), "rest-key");

  private static String fixture() throws IOException {
    return new ClassPathResource("fixtures/place/kakao_blog_sample.json")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void KakaoAK_키로_정확도순_검색하고_태그와_엔티티를_걷어_낸다() throws IOException {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/blog?")))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "KakaoAK rest-key"))
        .andExpect(queryParam("size", "3"))
        .andExpect(queryParam("sort", "accuracy"))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    List<PlaceClientResDTO.ReviewLink> links =
        client.search(new PlaceClientReqDTO.ReviewSearch("도쿄 国立西洋美術館", 3));

    server.verify();
    // 주소 없는 문서는 뺀다.
    assertThat(links).hasSize(2);
    PlaceClientResDTO.ReviewLink first = links.getFirst();
    assertThat(first.title()).isEqualTo("도쿄 국립서양미술관 르 코르뷔지에 \"본관\" 관람 후기");
    assertThat(first.snippet()).contains("& 상설전").doesNotContain("<b>");
    assertThat(first.siteName()).isEqualTo("여행 기록장");
    assertThat(first.thumbnailUrl()).startsWith("https://search1.kakaocdn.net/");
    assertThat(first.postedAt()).isEqualTo(Instant.parse("2026-11-20T09:30:00Z"));
    // 썸네일이 비면 null(원문 og:image로 채울 수 있게), 블로그 이름이 비면 호스트를 쓴다.
    PlaceClientResDTO.ReviewLink second = links.get(1);
    assertThat(second.thumbnailUrl()).isNull();
    assertThat(second.siteName()).isEqualTo("blog.naver.com");
  }

  @Test
  void 검색어의_중괄호와_더하기를_그대로_보낸다() throws IOException {
    String query = "도쿄 {카페} C++";
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/blog?")))
        .andExpect(request ->
            assertThat(
                    java.net.URLDecoder.decode(
                        org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI())
                            .build()
                            .getQueryParams()
                            .getFirst("query"),
                        StandardCharsets.UTF_8))
                .isEqualTo(query))
        .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

    assertThat(client.search(new PlaceClientReqDTO.ReviewSearch(query, 3))).hasSize(2);
  }

  @Test
  void 쿼터_초과는_후기_검색_실패다() {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/blog")))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

    assertThatThrownBy(() -> client.search(new PlaceClientReqDTO.ReviewSearch("도쿄", 3)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.REVIEW_SEARCH_FAILED));
  }

  @Test
  void 키가_없으면_부르지_않는다() {
    KakaoReviewLinkClient unconfigured = new KakaoReviewLinkClient(builder.build(), "");

    assertThatThrownBy(() -> unconfigured.search(new PlaceClientReqDTO.ReviewSearch("도쿄", 3)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_NOT_CONFIGURED));
  }
}
