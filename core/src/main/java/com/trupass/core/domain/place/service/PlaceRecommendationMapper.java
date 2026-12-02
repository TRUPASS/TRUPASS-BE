package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationGroup;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.domain.place.entity.PlaceRecommendationSource;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 저장한 장소 추천을 화면 응답으로 바꾼다. */
final class PlaceRecommendationMapper {
  static final String PLACE_DATA = "Overture Maps";

  /** 대표 사진 출처({@code photoSource}): 이미지 검색으로 찾아 저장한 사진. */
  static final String PHOTO_IMAGE_SEARCH = "IMAGE_SEARCH";

  /** 대표 사진 출처({@code photoSource}): 응답을 만들 때 찾은 Google Maps 사진. 화면에 출처를 표시해야 한다. */
  static final String PHOTO_GOOGLE_MAPS = "GOOGLE_MAPS";

  private static final String MAP_SEARCH = "https://www.google.com/maps/search/?api=1&query=";

  private PlaceRecommendationMapper() {}

  /**
   * @param currentStay 지금 고른 조합의 숙소. 추천 기준 숙소와 같은지({@code hotel.current}) 볼 때 쓴다.
   * @param hotelLatitude 추천 기준 숙소 위도. 저장한 값이 없으면 캐시에서 채운 값이고, 그래도 없으면 {@code null}.
   * @param hotelLongitude 추천 기준 숙소 경도. 위도와 같다.
   */
  static PlaceResDTO.Recommendation toResponse(
      PlaceRecommendationStore.Loaded loaded,
      SelectedStay currentStay,
      Double hotelLatitude,
      Double hotelLongitude) {
    return toResponse(loaded, currentStay, hotelLatitude, hotelLongitude, Map.of());
  }

  /**
   * @param mapPhotos 사진이 없는 장소에 채울 지도 서비스 사진(열쇠는 항목 id). 저장하지 않고 이번 응답에만 쓴다({@link
   *     PlaceMapPhotoFinder}).
   */
  static PlaceResDTO.Recommendation toResponse(
      PlaceRecommendationStore.Loaded loaded,
      SelectedStay currentStay,
      Double hotelLatitude,
      Double hotelLongitude,
      Map<Long, PlaceMapPhotoFinder.MapPhoto> mapPhotos) {
    PlaceRecommendation r = loaded.recommendation();
    Map<String, List<PlaceResDTO.RecommendedPlace>> placesByGroup = new LinkedHashMap<>();
    int reviewCount = 0;
    Map<String, Integer> reviewSites = new LinkedHashMap<>();
    for (PlaceRecommendationItem item : loaded.items()) {
      List<PlaceResDTO.Review> reviews =
          loaded.reviews().getOrDefault(item.getId(), List.of()).stream()
              .map(PlaceRecommendationMapper::toReview)
              .toList();
      reviewCount += reviews.size();
      reviews.stream()
          .map(PlaceResDTO.Review::siteName)
          .filter(Objects::nonNull)
          .forEach(site -> reviewSites.merge(site, 1, Integer::sum));
      placesByGroup
          .computeIfAbsent(item.getGroupKey(), key -> new ArrayList<>())
          .add(toPlace(item, r.getCityCode(), reviews, mapPhotos.get(item.getId())));
    }
    List<PlaceResDTO.RecommendedGroup> groups = new ArrayList<>();
    for (PlaceRecommendationGroup group : loaded.groups()) {
      groups.add(
          new PlaceResDTO.RecommendedGroup(
              group.getGroupKey(),
              group.getTitle(),
              group.getSub(),
              group.getRadiusMeters(),
              placesByGroup.getOrDefault(group.getGroupKey(), List.of())));
    }
    List<PlaceResDTO.Source> sources =
        loaded.sources().stream().map(PlaceRecommendationMapper::toSource).toList();
    return new PlaceResDTO.Recommendation(
        currentStay.searchId(),
        currentStay.versionNo(),
        r.getRecommendationNo(),
        r.getCreatedAt(),
        new PlaceResDTO.Hotel(
            r.getStayOfferId(),
            r.getHotelName(),
            r.getHotelAddress(),
            hotelLatitude,
            hotelLongitude,
            r.getStayOfferId().equals(currentStay.stayOfferId())),
        r.getArea(),
        r.getAreaKo(),
        r.getRequestText(),
        r.getRevisions(),
        r.getPhrases(),
        r.getSelectedBy().name(),
        loaded.items().size(),
        groups,
        sources,
        new PlaceResDTO.SourceSummary(
            PLACE_DATA,
            loaded.items().size(),
            r.getEngine(),
            sources.size(),
            reviewCount,
            reviewSites.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder()))
                .map(Map.Entry::getKey)
                .toList()),
        notices(r),
        PlaceSearchService.DATA_NOTICE.formatted(r.getDataRelease()));
  }

  /** 저장한 안내(웹 검색 · AI 선정)에 지금 후기 상태의 안내를 더한다. 후기는 다시 찾으므로 저장하지 않고 그때그때 만든다. */
  private static List<String> notices(PlaceRecommendation r) {
    List<String> notices = new ArrayList<>(r.getNotices());
    PlaceSearchService.reviewNotice(r.getReviewFailures()).ifPresent(notices::add);
    return List.copyOf(notices);
  }

  static PlaceResDTO.RecommendedPlace toPlace(
      PlaceRecommendationItem item, String cityCode, List<PlaceResDTO.Review> reviews) {
    return toPlace(item, cityCode, reviews, null);
  }

  /**
   * @param mapPhoto 지도 서비스에서 찾은 사진. 저장한 사진(이미지 검색)이 없을 때만 쓴다. 없으면 {@code null}.
   */
  static PlaceResDTO.RecommendedPlace toPlace(
      PlaceRecommendationItem item,
      String cityCode,
      List<PlaceResDTO.Review> reviews,
      PlaceMapPhotoFinder.MapPhoto mapPhoto) {
    String name = item.getNameKo() != null ? item.getNameKo() : item.getName();
    String mapUrl =
        mapUrl(
            item.getName(), cityCode, item.getAddress(), item.getLatitude(), item.getLongitude());
    String photoUrl = item.getPhotoUrl() != null ? item.getPhotoUrl() : item.getPhotoThumbnailUrl();
    String photoThumbnailUrl = item.getPhotoThumbnailUrl();
    String photoPageUrl = item.getPhotoPageUrl();
    String photoSource = photoUrl != null ? PHOTO_IMAGE_SEARCH : null;
    String photoAuthor = null;
    if (photoUrl == null && mapPhoto != null && mapPhoto.photoUrl() != null) {
      photoUrl = mapPhoto.photoUrl();
      photoThumbnailUrl = null;
      // 그 사진의 Google Maps 주소가 없으면 장소의 지도 링크를 출처로 건다.
      photoPageUrl = mapPhoto.pageUrl() != null ? mapPhoto.pageUrl() : mapUrl;
      photoSource = PHOTO_GOOGLE_MAPS;
      photoAuthor = mapPhoto.author();
    }
    return new PlaceResDTO.RecommendedPlace(
        item.getDisplayNo(),
        name,
        item.getName(),
        item.getNameAlt(),
        item.getKind(),
        item.getReason(),
        item.getFitPhrase(),
        item.getCategory(),
        item.getLatitude(),
        item.getLongitude(),
        item.getDistanceMeters(),
        WalkTime.distanceText(item.getDistanceMeters()),
        WalkTime.minutes(item.getDistanceMeters()),
        WalkTime.walkText(item.getDistanceMeters()),
        item.getWebsite(),
        mapUrl,
        item.getAddress(),
        item.getEvidenceNos(),
        photoUrl,
        photoThumbnailUrl,
        photoPageUrl,
        photoSource,
        photoAuthor,
        reviews);
  }

  /**
   * 구글 지도 검색 링크. 현지 이름에 도시와 주소를 붙여 찾는다("サントリー美術館 東京 赤坂9丁目7-4", 일본 밖 도시는 영문 도시명 "Da Nang"). 주소가 없으면
   * 좌표로 찾는다.
   */
  static String mapUrl(String name, String cityCode, String address, double lat, double lon) {
    String query =
        address == null || address.isBlank()
            ? String.format(Locale.ROOT, "%.6f,%.6f", lat, lon)
            : String.join(
                " ",
                List.of(name, PlaceSearchService.cityLocal(cityCode), address.strip()).stream()
                    .filter(part -> !part.isBlank())
                    .toList());
    return MAP_SEARCH + URLEncoder.encode(query, StandardCharsets.UTF_8);
  }

  private static PlaceResDTO.Review toReview(PlaceRecommendationReview review) {
    return new PlaceResDTO.Review(
        review.getUrl(),
        review.getTitle(),
        review.getSiteName(),
        review.getThumbnailUrl(),
        review.getThumbnailSource(),
        review.getPostedAt());
  }

  private static PlaceResDTO.Source toSource(PlaceRecommendationSource source) {
    return new PlaceResDTO.Source(
        source.getSourceNo(),
        source.getUrl(),
        source.getTitle(),
        source.getSiteName(),
        source.getUsage());
  }
}
