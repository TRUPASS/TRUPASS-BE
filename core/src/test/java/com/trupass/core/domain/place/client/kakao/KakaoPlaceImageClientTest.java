package com.trupass.core.domain.place.client.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 카카오 이미지 검색. 응답은 Kakao Developers 문서의 형식(documents[thumbnail_url, image_url, doc_url ...])대로 만든
 * 예시다.
 */
class KakaoPlaceImageClientTest {
  private static final String BASE = "https://kakao.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final KakaoPlaceImageClient client =
      new KakaoPlaceImageClient(builder.build(), "rest-key");

  @Test
  void KakaoAK_키로_정확도순_검색하고_썸네일이_https인_첫_문서를_고른다() {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image?")))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "KakaoAK rest-key"))
        .andExpect(queryParam("size", "5"))
        .andExpect(queryParam("sort", "accuracy"))
        .andRespond(
            withSuccess(
                """
                {"meta": {"total_count": 3, "pageable_count": 3, "is_end": true},
                 "documents": [
                   {"collection": "blog", "thumbnail_url": "http://t1.daumcdn.net/a",
                    "image_url": "https://img.example/a.jpg", "width": 800, "height": 600,
                    "display_sitename": "블로그", "doc_url": "https://blog.example/a",
                    "datetime": "2026-11-20T18:30:00.000+09:00"},
                   {"collection": "cafe", "thumbnail_url": " https://search1.kakaocdn.net/b ",
                    "image_url": "https://img.example/b.jpg", "width": 800, "height": 600,
                    "display_sitename": "카페", "doc_url": "https://cafe.example/b",
                    "datetime": "2026-11-20T18:30:00.000+09:00"},
                   {"collection": "blog", "thumbnail_url": "https://search1.kakaocdn.net/c",
                    "image_url": "https://img.example/c.jpg", "doc_url": "https://blog.example/c"}
                 ]}
                """,
                MediaType.APPLICATION_JSON));

    PlaceClientResDTO.PlaceImage image = client.search("도쿄 국립서양미술관").orElseThrow();

    server.verify();
    // 썸네일이 http인 첫 문서는 건너뛴다(화면에서 섞인 콘텐츠로 막힌다).
    assertThat(image.thumbnailUrl()).isEqualTo("https://search1.kakaocdn.net/b");
    assertThat(image.imageUrl()).isEqualTo("https://img.example/b.jpg");
    assertThat(image.pageUrl()).isEqualTo("https://cafe.example/b");
  }

  @Test
  void 원본이_https가_아니면_비우고_문서_주소는_http까지만_쓴다() {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image")))
        .andRespond(
            withSuccess(
                """
                {"documents": [
                  {"thumbnail_url": "https://search1.kakaocdn.net/a",
                   "image_url": "http://img.example/a.jpg", "doc_url": "javascript:alert(1)"}
                ]}
                """,
                MediaType.APPLICATION_JSON));

    PlaceClientResDTO.PlaceImage image = client.search("도쿄").orElseThrow();

    assertThat(image.thumbnailUrl()).isEqualTo("https://search1.kakaocdn.net/a");
    assertThat(image.imageUrl()).isNull();
    assertThat(image.pageUrl()).isNull();
    assertThat(
            KakaoPlaceImageClient.urlWith(
                "http://blog.example/a", java.util.List.of("http", "https")))
        .isEqualTo("http://blog.example/a");
  }

  @Test
  void 결과가_없거나_https_썸네일이_없으면_빈_값이다() {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image")))
        .andRespond(withSuccess("{\"documents\": []}", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image")))
        .andRespond(
            withSuccess(
                "{\"documents\": [{\"thumbnail_url\": \"http://t1.daumcdn.net/a\"}]}",
                MediaType.APPLICATION_JSON));

    assertThat(client.search("없는 곳")).isEmpty();
    assertThat(client.search("없는 곳")).isEmpty();
  }

  @Test
  void 검색어의_중괄호와_더하기를_그대로_보낸다() {
    String query = "도쿄 {카페} C++";
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image?")))
        .andExpect(request ->
            assertThat(
                    java.net.URLDecoder.decode(
                        org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI())
                            .build()
                            .getQueryParams()
                            .getFirst("query"),
                        StandardCharsets.UTF_8))
                .isEqualTo(query))
        .andRespond(withSuccess("{\"documents\": []}", MediaType.APPLICATION_JSON));

    assertThat(client.search(query)).isEmpty();
  }

  @Test
  void 쿼터_초과는_사진_검색_실패다() {
    server
        .expect(requestTo(Matchers.startsWith(BASE + "/v2/search/image")))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

    assertThatThrownBy(() -> client.search("도쿄"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED));
  }

  @Test
  void 키가_없으면_부르지_않는다() {
    KakaoPlaceImageClient unconfigured = new KakaoPlaceImageClient(builder.build(), " ");

    assertThatThrownBy(() -> unconfigured.search("도쿄"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_NOT_CONFIGURED));
  }
}
