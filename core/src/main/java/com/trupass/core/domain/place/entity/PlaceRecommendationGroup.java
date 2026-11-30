package com.trupass.core.domain.place.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 장소 추천의 화면 묶음 하나(요청 맞춤 · 많이 찾는 명소 · 주변 음식점 · 쇼핑). */
@Entity
@Table(name = "place_recommendation_groups")
public class PlaceRecommendationGroup {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  /** fit | sight | food | shopping */
  @Column(name = "group_key", nullable = false, length = 16)
  private String groupKey;

  @Column(nullable = false)
  private int position;

  @Column(nullable = false, length = 30)
  private String title;

  /** 묶음 설명(예: "숙소 2km 이내", "미술관 · 건축물 탐방"). */
  @Column(length = 200)
  private String sub;

  @Column(name = "radius_meters", nullable = false)
  private int radiusMeters;

  protected PlaceRecommendationGroup() {}

  public PlaceRecommendationGroup(
      Long recommendationId,
      String groupKey,
      int position,
      String title,
      String sub,
      int radiusMeters) {
    this.recommendationId = recommendationId;
    this.groupKey = groupKey;
    this.position = position;
    this.title = title;
    this.sub = sub;
    this.radiusMeters = radiusMeters;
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

  public int getPosition() {
    return position;
  }

  public String getTitle() {
    return title;
  }

  public String getSub() {
    return sub;
  }

  public int getRadiusMeters() {
    return radiusMeters;
  }
}
