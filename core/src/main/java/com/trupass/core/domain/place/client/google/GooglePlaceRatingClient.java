package com.trupass.core.domain.place.client.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.PlaceRatingClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import java.time.Clock;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Google Places API(New)의 평점. 장소 ID는 사진과 같은 무료 검색 · 30일 캐시로 찾고, {@code GET /v1/places/{id}}를 필드 마스크
 * {@code rating,userRatingCount,googleMapsUri}로 부른다(Place Details Enterprise, 무료 월 1,000회).
 *
 * <p>평점은 저장하지 않는다. Google 약관이 저장을 허락하는 것은 장소 ID와 좌표(30일)뿐이다.
 */
public final class GooglePlaceRatingClient implements PlaceRatingClient {
  static final String FIELD_MASK = "rating,userRatingCount,googleMapsUri";

  private final PlaceMapPhotoClient placeIds;
  private final GoogleMapsCall call;
  private final String apiKey;

  /**
   * @param placeIds 장소 ID를 찾는 client(캐시로 감싼 것). {@link PlaceMapPhotoClient#placeId}만 쓴다
   */
  public GooglePlaceRatingClient(
      PlaceMapPhotoClient placeIds,
      RestClient restClient,
      String apiKey,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      Clock clock) {
    this.placeIds = placeIds;
    this.call = new GoogleMapsCall(restClient, repository, policy, clock);
    this.apiKey = apiKey.strip();
  }

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public Optional<PlaceClientResDTO.MapRating> rating(
      String name, double latitude, double longitude) {
    return placeIds
        .placeId(name, latitude, longitude)
        .flatMap(this::details)
        .filter(d -> d.rating() != null && d.rating() >= 1 && d.rating() <= 5)
        .filter(d -> d.userRatingCount() != null && d.userRatingCount() > 0)
        .map(d ->
            new PlaceClientResDTO.MapRating(
                d.rating(),
                d.userRatingCount(),
                GooglePlacePhotoClient.mapsUrl(d.googleMapsUri())));
  }

  private Optional<Details> details(String placeId) {
    return call.run(
        Details.class,
        restClient ->
            restClient
                .get()
                .uri("/v1/places/{placeId}", placeId)
                .header("X-Goog-Api-Key", apiKey)
                .header("X-Goog-FieldMask", FIELD_MASK)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(byte[].class));
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Details(Double rating, Integer userRatingCount, String googleMapsUri) {}
}
