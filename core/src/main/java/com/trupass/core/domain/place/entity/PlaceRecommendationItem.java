package com.trupass.core.domain.place.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 장소 추천에서 고른 장소 하나. 장소 데이터({@code places})를 참조하지 않고 고른 때의 값을 그대로 둔다. 장소 데이터를 다시 넣으면 {@code
 * placeId}는 없는 값이 될 수 있다({@code sourceId}는 그대로다).
 */
@Entity
@Table(name = "place_recommendation_items")
public class PlaceRecommendationItem {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  @Column(name = "group_key", nullable = false, length = 16)
  private String groupKey;

  /** 지도 번호(묶음을 이어서 1부터). */
  @Column(name = "display_no", nullable = false)
  private int displayNo;

  @Column(name = "place_id")
  private Long placeId;

  @Column(name = "source_id", length = 64)
  private String sourceId;

  /** 현지 이름(일본은 대개 일본어, 다른 나라는 현지어·영어). */
  @Column(nullable = false, length = 300)
  private String name;

  /** AI가 붙인 한국어 이름. 점수 순으로 골랐으면 {@code null}. */
  @Column(name = "name_ko", length = 100)
  private String nameKo;

  @Column(name = "name_alt", length = 300)
  private String nameAlt;

  @Column(length = 20)
  private String kind;

  /** 한 줄 이유. */
  @Column(length = 80)
  private String reason;

  /** 이 장소와 맞는 요청 구절. */
  @Column(name = "fit_phrase", length = 30)
  private String fitPhrase;

  @Column(length = 80)
  private String category;

  @Column(nullable = false)
  private double latitude;

  @Column(nullable = false)
  private double longitude;

  @Column(name = "distance_meters", nullable = false)
  private int distanceMeters;

  @Column(length = 500)
  private String website;

  @Column(length = 300)
  private String address;

  /** 근거 번호(쉼표로 이음). */
  @Column(name = "evidence_nos", length = 200)
  private String evidenceNos;

  /** 표시 전용 대표 사진 원본 주소(https). 없으면 {@code null}. */
  @Column(name = "photo_url", columnDefinition = "TEXT")
  private String photoUrl;

  /** 대표 사진 썸네일 주소(https). */
  @Column(name = "photo_thumbnail_url", columnDefinition = "TEXT")
  private String photoThumbnailUrl;

  /** 대표 사진이 실린 문서 주소. */
  @Column(name = "photo_page_url", columnDefinition = "TEXT")
  private String photoPageUrl;

  protected PlaceRecommendationItem() {}

  public PlaceRecommendationItem(
      Long recommendationId,
      String groupKey,
      int displayNo,
      Long placeId,
      String sourceId,
      String name,
      String nameKo,
      String nameAlt,
      String kind,
      String reason,
      String fitPhrase,
      String category,
      double latitude,
      double longitude,
      int distanceMeters,
      String website,
      String address,
      List<Integer> evidenceNos) {
    this.recommendationId = recommendationId;
    this.groupKey = groupKey;
    this.displayNo = displayNo;
    this.placeId = placeId;
    this.sourceId = sourceId;
    this.name = name;
    this.nameKo = nameKo;
    this.nameAlt = nameAlt;
    this.kind = kind;
    this.reason = reason;
    this.fitPhrase = fitPhrase;
    this.category = category;
    this.latitude = latitude;
    this.longitude = longitude;
    this.distanceMeters = distanceMeters;
    this.website = website;
    this.address = address;
    this.evidenceNos =
        evidenceNos == null || evidenceNos.isEmpty()
            ? null
            : evidenceNos.stream().map(String::valueOf).collect(Collectors.joining(","));
  }

  public Long getId() {
    return id;
  }

  public Long getRecommendationId() {
    return recommendationId;
  }

  public String getGroupKey() {
    return groupKey;
  }

  public int getDisplayNo() {
    return displayNo;
  }

  public Long getPlaceId() {
    return placeId;
  }

  public String getSourceId() {
    return sourceId;
  }

  public String getName() {
    return name;
  }

  public String getNameKo() {
    return nameKo;
  }

  public String getNameAlt() {
    return nameAlt;
  }

  public String getKind() {
    return kind;
  }

  public String getReason() {
    return reason;
  }

  public String getFitPhrase() {
    return fitPhrase;
  }

  public String getCategory() {
    return category;
  }

  public double getLatitude() {
    return latitude;
  }

  public double getLongitude() {
    return longitude;
  }

  public int getDistanceMeters() {
    return distanceMeters;
  }

  public String getWebsite() {
    return website;
  }

  public String getAddress() {
    return address;
  }

  public String getPhotoUrl() {
    return photoUrl;
  }

  public String getPhotoThumbnailUrl() {
    return photoThumbnailUrl;
  }

  public String getPhotoPageUrl() {
    return photoPageUrl;
  }

  /** 대표 사진을 바꾼다. 찾은 사진이 없으면 모두 {@code null}로 넘긴다. */
  public void changePhoto(String photoUrl, String photoThumbnailUrl, String photoPageUrl) {
    this.photoUrl = photoUrl;
    this.photoThumbnailUrl = photoThumbnailUrl;
    this.photoPageUrl = photoPageUrl;
  }

  public List<Integer> getEvidenceNos() {
    if (evidenceNos == null || evidenceNos.isEmpty()) {
      return List.of();
    }
    return Arrays.stream(evidenceNos.split(",")).map(Integer::valueOf).toList();
  }
}
