package com.trupass.core.domain.place.client.searxng;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 자체 호스팅 SearXNG({@code GET /search?format=json}). 키가 없고 호출 한도도 없지만, SearXNG는 여러 검색엔진의 결과 화면을 모아 오는
 * 메타검색이라 상위 엔진이 막으면 결과가 비거나 줄어든다. 응답의 {@code unresponsive_engines}를 로그로 남긴다.
 *
 * <p>JSON 출력은 SearXNG 기본 설정에서 꺼져 있어(403) {@code infra/searxng/settings.yml}에서 켠다. 주소({@code
 * trupass.places.searxng.base-url})가 비어 있으면 부를 수 없다.
 */
public class SearxngPlaceWebSearchClient implements PlaceWebSearchClient {
  public static final String ENGINE = "searxng";
  private static final Logger log = LoggerFactory.getLogger(SearxngPlaceWebSearchClient.class);

  private final RestClient restClient;
  private final boolean configured;

  public SearxngPlaceWebSearchClient(RestClient restClient, String baseUrl) {
    this.restClient = restClient;
    this.configured = baseUrl != null && !baseUrl.isBlank();
  }

  @Override
  public String engine() {
    return ENGINE;
  }

  @Override
  public boolean configured() {
    return configured;
  }

  @Override
  public List<PlaceClientResDTO.WebDocument> search(PlaceClientReqDTO.WebSearch request) {
    if (!configured) {
      throw new GeneralException(PlaceErrorCode.SEARCH_NOT_CONFIGURED);
    }
    SearchResponse response;
    try {
      response =
          restClient
              .get()
              .uri(
                  // 값은 URI 변수로 넘긴다. 검색어의 {, }, +가 템플릿이나 공백으로 해석되지 않게 모두 인코딩된다.
                  uri ->
                      uri.path("/search")
                          .queryParam("q", "{q}")
                          .queryParam("format", "json")
                          .queryParam("language", "{language}")
                          .queryParam("categories", "general")
                          .queryParam("safesearch", 1)
                          .build(
                              Map.of(
                                  "q",
                                  request.query(),
                                  "language",
                                  Objects.requireNonNullElse(request.language(), "ko"))))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .body(SearchResponse.class);
    } catch (RestClientResponseException e) {
      // 403이면 settings.yml에서 search.formats에 json을 넣지 않은 것이다.
      log.warn("searxng search failed: status={}", e.getStatusCode().value());
      throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED, e);
    } catch (RestClientException e) {
      throw PlaceClientErrors.toException(e, PlaceErrorCode.WEB_SEARCH_FAILED);
    }
    return toDocuments(response, request.limit());
  }

  static List<PlaceClientResDTO.WebDocument> toDocuments(SearchResponse response, int limit) {
    if (response == null) {
      throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED);
    }
    if (response.unresponsiveEngines() != null && !response.unresponsiveEngines().isEmpty()) {
      log.info("searxng unresponsive engines: {}", response.unresponsiveEngines());
    }
    if (response.results() == null) {
      return List.of();
    }
    List<PlaceClientResDTO.WebDocument> documents = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (Result result : response.results()) {
      if (documents.size() >= limit) {
        break;
      }
      if (result.url() == null || result.url().isBlank() || !seen.add(result.url())) {
        continue;
      }
      documents.add(
          new PlaceClientResDTO.WebDocument(
              result.url(),
              blankToNull(result.title()),
              blankToNull(result.content()),
              firstNonBlank(result.thumbnail(), result.imgSrc()),
              PlaceClientResDTO.hostOf(result.url()),
              PlaceClientResDTO.parseInstant(result.publishedDate()),
              result.engine()));
    }
    return documents;
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static String firstNonBlank(String a, String b) {
    String first = blankToNull(a);
    return first != null ? first : blankToNull(b);
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record SearchResponse(
      List<Result> results,
      @JsonProperty("unresponsive_engines") List<List<String>> unresponsiveEngines) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Result(
      String url,
      String title,
      String content,
      String engine,
      String thumbnail,
      @JsonProperty("img_src") String imgSrc,
      String publishedDate) {}
}
