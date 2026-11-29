package com.trupass.core.domain.place.client.exa;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Exa 검색({@code POST /search}). 무료 플랜은 카드 없이 매월 $10 크레딧이다(가벼운 검색 약 2,500회, 2026-11 기준).
 *
 * <p>본문은 앞부분 {@value #TEXT_CHARACTERS}자만 받아 발췌로 쓴다. 결과마다 대표 이미지({@code image})가 오면 후기 썸네일로 쓴다. 검색
 * 방식({@code type})은 설정으로 바꾼다(기본 {@code auto}).
 */
public class ExaPlaceWebSearchClient implements PlaceWebSearchClient {
  public static final String ENGINE = "exa";
  private static final int TEXT_CHARACTERS = 400;
  private static final Logger log = LoggerFactory.getLogger(ExaPlaceWebSearchClient.class);

  private final RestClient restClient;
  private final boolean configured;
  private final String searchType;

  public ExaPlaceWebSearchClient(RestClient restClient, String apiKey, String searchType) {
    this.configured = apiKey != null && !apiKey.isBlank();
    this.restClient =
        configured
            ? restClient.mutate().defaultHeader("x-api-key", apiKey.strip()).build()
            : restClient;
    this.searchType = searchType == null || searchType.isBlank() ? "auto" : searchType.strip();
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
              .body(
                  new SearchRequest(
                      request.query(),
                      searchType,
                      request.limit(),
                      new Contents(new Text(TEXT_CHARACTERS))))
              .retrieve()
              .body(SearchResponse.class);
    } catch (RestClientResponseException e) {
      log.warn("exa search failed: status={}", e.getStatusCode().value());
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
              snippet(result.text()),
              result.image() == null || result.image().isBlank() ? null : result.image(),
              PlaceClientResDTO.hostOf(result.url()),
              PlaceClientResDTO.parseInstant(result.publishedDate()),
              ENGINE));
    }
    return documents;
  }

  private static String snippet(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    String flat = text.replaceAll("\\s+", " ").strip();
    return flat.length() <= TEXT_CHARACTERS ? flat : flat.substring(0, TEXT_CHARACTERS);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record SearchRequest(String query, String type, int numResults, Contents contents) {}

  record Contents(Text text) {}

  record Text(int maxCharacters) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record SearchResponse(List<Result> results) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Result(String url, String title, String text, String image, String publishedDate) {}
}
