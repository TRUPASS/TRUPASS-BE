package com.trupass.core.domain.place.client.kakao;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 카카오(다음) 블로그 검색({@code GET /v2/search/blog}). 무료이고 카드가 필요 없다(블로그 검색 하루 30,000건, Kakao Developers
 * 쿼터 문서).
 *
 * <p>결과마다 대표 썸네일({@code thumbnail})이 온다. 제목·요약에는 검색어를 감싼 {@code <b>} 태그와 HTML 엔티티가 섞여 있어 글자만 남긴다.
 * 결과는 화면 표시 전용이다({@link ReviewLinkClient}).
 */
public class KakaoReviewLinkClient implements ReviewLinkClient {
  private static final int MAX_SIZE = 50;
  private static final Logger log = LoggerFactory.getLogger(KakaoReviewLinkClient.class);

  private final RestClient restClient;
  private final boolean configured;

  public KakaoReviewLinkClient(RestClient restClient, String restApiKey) {
    this.configured = restApiKey != null && !restApiKey.isBlank();
    this.restClient =
        configured
            ? restClient
                .mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "KakaoAK " + restApiKey.strip())
                .build()
            : restClient;
  }

  @Override
  public List<PlaceClientResDTO.ReviewLink> search(PlaceClientReqDTO.ReviewSearch request) {
    if (!configured) {
      throw new GeneralException(PlaceErrorCode.SEARCH_NOT_CONFIGURED);
    }
    int size = Math.clamp(request.limit(), 1, MAX_SIZE);
    BlogResponse response;
    try {
      response =
          restClient
              .get()
              .uri(
                  // 검색어는 URI 변수로 넘겨 {, }, +까지 인코딩한다.
                  uri ->
                      uri.path("/v2/search/blog")
                          .queryParam("query", "{query}")
                          .queryParam("size", size)
                          .queryParam("sort", "accuracy")
                          .build(Map.of("query", request.query())))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .body(BlogResponse.class);
    } catch (RestClientResponseException e) {
      // 401: 키 오류, 429: 쿼터 초과
      log.warn("kakao blog search failed: status={}", e.getStatusCode().value());
      throw new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED, e);
    } catch (RestClientException e) {
      throw PlaceClientErrors.toException(e, PlaceErrorCode.REVIEW_SEARCH_FAILED);
    }
    return toLinks(response);
  }

  static List<PlaceClientResDTO.ReviewLink> toLinks(BlogResponse response) {
    if (response == null) {
      throw new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED);
    }
    if (response.documents() == null) {
      return List.of();
    }
    List<PlaceClientResDTO.ReviewLink> links = new ArrayList<>();
    for (Document document : response.documents()) {
      if (document.url() == null || document.url().isBlank()) {
        continue;
      }
      links.add(
          new PlaceClientResDTO.ReviewLink(
              document.url(),
              plainText(document.title()),
              plainText(document.contents()),
              siteName(document),
              document.thumbnail() == null || document.thumbnail().isBlank()
                  ? null
                  : document.thumbnail(),
              PlaceClientResDTO.parseInstant(document.datetime())));
    }
    return links;
  }

  /** {@code <b>오호리</b> 공원 &amp; 미술관} → {@code 오호리 공원 & 미술관} */
  static String plainText(String html) {
    if (html == null || html.isBlank()) {
      return null;
    }
    String text = Jsoup.parse(html).text().strip();
    return text.isEmpty() ? null : text;
  }

  private static String siteName(Document document) {
    String blog = plainText(document.blogname());
    return blog != null ? blog : PlaceClientResDTO.hostOf(document.url());
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record BlogResponse(List<Document> documents) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Document(
      String title,
      String contents,
      String url,
      String blogname,
      String thumbnail,
      String datetime) {}
}
