package com.trupass.core.domain.place.client.tavily;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Tavily 검색({@code POST /search}). 무료 플랜은 카드 없이 월 1,000 크레딧이고 basic 검색 1회가 1크레딧이다.
 *
 * <p>{@code include_images}를 켜면 결과마다 그 페이지에서 뽑은 이미지가 와서 후기 썸네일로 쓴다. 이미지 항목은 문자열이거나 {@code {url,
 * description}} 객체라 둘 다 받는다.
 */
public class TavilyPlaceWebSearchClient implements PlaceWebSearchClient {
  public static final String ENGINE = "tavily";
  private static final Logger log = LoggerFactory.getLogger(TavilyPlaceWebSearchClient.class);

  private final RestClient restClient;
  private final boolean configured;

  public TavilyPlaceWebSearchClient(RestClient restClient, String apiKey) {
    this.configured = apiKey != null && !apiKey.isBlank();
    this.restClient =
        configured
            ? restClient
                .mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.strip())
                .build()
            : restClient;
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
              .post()
              .uri("/search")
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON)
              .body(new SearchRequest(request.query(), "basic", request.limit(), true, true))
              .retrieve()
              .body(SearchResponse.class);
    } catch (RestClientResponseException e) {
      // 401: 키 오류, 432·433: 월 한도 초과(Tavily 고유 코드), 429: 분당 한도
      log.warn("tavily search failed: status={}", e.getStatusCode().value());
      throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED, e);
    } catch (ResourceAccessException e) {
      throw new GeneralException(PlaceErrorCode.SEARCH_TIMEOUT, e);
    } catch (RestClientException e) {
      throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED, e);
    }
    return toDocuments(response, request.limit());
  }

  static List<PlaceClientResDTO.WebDocument> toDocuments(SearchResponse response, int limit) {
    if (response == null) {
      throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED);
    }
    if (response.results() == null) {
      return List.of();
    }
    List<PlaceClientResDTO.WebDocument> documents = new ArrayList<>();
    for (Result result : response.results()) {
      if (documents.size() >= limit) {
        break;
      }
      if (result.url() == null || result.url().isBlank()) {
        continue;
      }
      documents.add(
          new PlaceClientResDTO.WebDocument(
              result.url(),
              result.title(),
              result.content(),
              firstImage(result.images()),
              PlaceClientResDTO.hostOf(result.url()),
              PlaceClientResDTO.parseInstant(result.publishedDate()),
              ENGINE));
    }
    return documents;
  }

  /** 이미지 항목은 문자열 주소이거나 {@code {url, description}} 객체다. */
  private static String firstImage(List<Object> images) {
    if (images == null) {
      return null;
    }
    for (Object image : images) {
      if (image instanceof String url && !url.isBlank()) {
        return url;
      }
      if (image instanceof Map<?, ?> map
          && map.get("url") instanceof String url
          && !url.isBlank()) {
        return url;
      }
    }
    return null;
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record SearchRequest(
      String query,
      @JsonProperty("search_depth") String searchDepth,
      @JsonProperty("max_results") int maxResults,
      @JsonProperty("include_images") boolean includeImages,
      @JsonProperty("include_favicon") boolean includeFavicon) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record SearchResponse(List<Result> results) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Result(
      String url,
      String title,
      String content,
      List<Object> images,
      @JsonProperty("published_date") String publishedDate) {}
}
