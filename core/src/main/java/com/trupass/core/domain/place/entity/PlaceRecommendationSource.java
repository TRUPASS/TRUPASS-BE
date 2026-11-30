package com.trupass.core.domain.place.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 장소 추천에 쓴 웹 근거 한 건. 검색 API가 준 제목·주소만 두고 발췌는 두지 않는다. */
@Entity
@Table(name = "place_recommendation_sources")
public class PlaceRecommendationSource {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  /** 근거 번호. 장소의 근거 번호가 이 값을 가리킨다. */
  @Column(name = "source_no", nullable = false)
  private int sourceNo;

  @Column(nullable = false, columnDefinition = "TEXT")
  private String url;

  @Column(length = 500)
  private String title;

  @Column(name = "site_name", length = 200)
  private String siteName;

  /** AI_INPUT | LINK_ONLY */
  @Column(nullable = false, length = 16)
  private String usage;

  protected PlaceRecommendationSource() {}

  public PlaceRecommendationSource(
      Long recommendationId,
      int sourceNo,
      String url,
      String title,
      String siteName,
      String usage) {
    this.recommendationId = recommendationId;
    this.sourceNo = sourceNo;
    this.url = url;
    this.title = title;
    this.siteName = siteName;
    this.usage = usage;
  }

  public Long getId() {
    return id;
  }

  public Long getRecommendationId() {
    return recommendationId;
  }

  public int getSourceNo() {
    return sourceNo;
  }

  public String getUrl() {
    return url;
  }

  public String getTitle() {
    return title;
  }

  public String getSiteName() {
    return siteName;
  }

  public String getUsage() {
    return usage;
  }
}
