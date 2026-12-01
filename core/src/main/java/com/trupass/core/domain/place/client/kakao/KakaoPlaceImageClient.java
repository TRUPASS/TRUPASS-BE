package com.trupass.core.domain.place.client.kakao;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 카카오(다음) 이미지 검색({@code GET /v2/search/image}). 블로그 검색과 같은 키를 쓴다.
 *
 * <p>정확도순 앞쪽 몇 건 중 썸네일이 https인 첫 문서를 대표 사진으로 고른다. 원본 주소는 https일 때만 쓴다(http면 화면에서 섞인 콘텐츠로 막힌다). 결과는
 * 화면 표시 전용이다({@link PlaceImageClient}).
 */
public class KakaoPlaceImageClient implements PlaceImageClient {
  static final int SIZE = 5;
  private static final Logger log = LoggerFactory.getLogger(KakaoPlaceImageClient.class);

  private final RestClient restClient;
  private final boolean configured;

  public KakaoPlaceImageClient(RestClient restClient, String restApiKey) {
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
  public Optional<PlaceClientResDTO.PlaceImage> search(String query) {
    if (!configured) {
      throw new GeneralException(PlaceErrorCode.SEARCH_NOT_CONFIGURED);
    }
    ImageResponse response;
    try {
      response =
          restClient
              .get()
              .uri(
                  // 검색어는 URI 변수로 넘겨 {, }, +까지 인코딩한다.
                  uri ->
                      uri.path("/v2/search/image")
                          .queryParam("query", "{query}")
                          .queryParam("size", SIZE)
                          .queryParam("sort", "accuracy")
                          .build(Map.of("query", query)))
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .body(ImageResponse.class);
    } catch (RestClientResponseException e) {
      // 401: 키 오류, 429: 쿼터 초과
      log.warn("kakao image search failed: status={}", e.getStatusCode().value());
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED, e);
    } catch (RestClientException e) {
      throw PlaceClientErrors.toException(e, PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    return pick(response);
  }

  /** 썸네일이 https인 첫 문서. 없으면 빈 값이다. */
  static Optional<PlaceClientResDTO.PlaceImage> pick(ImageResponse response) {
    if (response == null) {
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    if (response.documents() == null) {
      return Optional.empty();
    }
    for (Document document : response.documents()) {
      String thumbnail = urlWith(document.thumbnailUrl(), List.of("https"));
      if (thumbnail == null) {
        continue;
      }
      return Optional.of(
          new PlaceClientResDTO.PlaceImage(
              urlWith(document.imageUrl(), List.of("https")),
              thumbnail,
              urlWith(document.docUrl(), List.of("http", "https"))));
    }
    return Optional.empty();
  }

  /** 주소가 {@code schemes} 중 하나이고 호스트가 있으면 앞뒤 공백을 뗀 주소, 아니면 {@code null}. */
  static String urlWith(String url, List<String> schemes) {
    if (url == null || url.isBlank()) {
      return null;
    }
    String text = url.strip();
    try {
      URI uri = URI.create(text);
      String scheme = uri.getScheme();
      if (scheme == null
          || !schemes.contains(scheme.toLowerCase(Locale.ROOT))
          || uri.getHost() == null) {
        return null;
      }
      return text;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ImageResponse(List<Document> documents) {}

  /** 쓰지 않는 칸(collection, width, height, display_sitename, datetime)은 읽지 않는다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Document(
      @JsonProperty("thumbnail_url") String thumbnailUrl,
      @JsonProperty("image_url") String imageUrl,
      @JsonProperty("doc_url") String docUrl) {}
}
