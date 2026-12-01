package com.trupass.core.domain.place.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 고른 장소의 표시 전용 후기 한 건(카카오 블로그 검색 등). 받은 그대로 화면에만 내고, 정해 둔 시간이 지나면 지우고 다시 찾는다. */
@Entity
@Table(name = "place_recommendation_reviews")
public class PlaceRecommendationReview {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "item_id", nullable = false)
  private Long itemId;

  @Column(nullable = false)
  private int position;

  @Column(nullable = false, columnDefinition = "TEXT")
  private String url;

  @Column(length = 500)
  private String title;

  @Column(name = "site_name", length = 200)
  private String siteName;

  @Column(name = "thumbnail_url", columnDefinition = "TEXT")
  private String thumbnailUrl;

  /** search | og:image | {@code null} */
  @Column(name = "thumbnail_source", length = 16)
  private String thumbnailSource;

  @Column(name = "posted_at")
  private Instant postedAt;

  protected PlaceRecommendationReview() {}

  public PlaceRecommendationReview(
      Long itemId,
      int position,
      String url,
      String title,
      String siteName,
      String thumbnailUrl,
      String thumbnailSource,
      Instant postedAt) {
    this.itemId = itemId;
    this.position = position;
    this.url = url;
    this.title = title;
    this.siteName = siteName;
    this.thumbnailUrl = thumbnailUrl;
    this.thumbnailSource = thumbnailSource;
    this.postedAt = postedAt;
  }

  public Long getId() {
    return id;
  }

  public Long getItemId() {
    return itemId;
  }

  public int getPosition() {
    return position;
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

  public String getThumbnailUrl() {
    return thumbnailUrl;
  }

  public String getThumbnailSource() {
    return thumbnailSource;
  }

  public Instant getPostedAt() {
    return postedAt;
  }
}
