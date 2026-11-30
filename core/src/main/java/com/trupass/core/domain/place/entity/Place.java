package com.trupass.core.domain.place.entity;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/**
 * 공개 장소 데이터(Overture Maps Places) 한 곳. tools/place-ingest가 넣고 core는 읽기만 한다.
 *
 * <p>{@code confidence}는 "실제로 있을 가능성"(0~1)이지 인기 점수가 아니다. 순위는 service가 거리·출처 수·웹 근거를 더해 정한다.
 */
@Entity
@Immutable
@Table(name = "places")
public class Place {

  @Id private Long id;

  @Column(name = "source_id", nullable = false, length = 64)
  private String sourceId;

  @Column(name = "city_code", nullable = false, length = 3)
  private String cityCode;

  @Column(nullable = false, length = 300)
  private String name;

  @Column(name = "name_alt", length = 300)
  private String nameAlt;

  @Enumerated(EnumType.STRING)
  @Column(name = "place_group", nullable = false, length = 16)
  private PlaceGroup placeGroup;

  @Column(length = 80)
  private String category;

  @Column(name = "category_path", length = 300)
  private String categoryPath;

  @Column(nullable = false)
  private double latitude;

  @Column(nullable = false)
  private double longitude;

  @Column(nullable = false)
  private float confidence;

  @Column(name = "source_count", nullable = false)
  private short sourceCount;

  @Column(length = 500)
  private String website;

  @Column(length = 300)
  private String address;

  @Column(name = "data_release", nullable = false, length = 32)
  private String dataRelease;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Place() {}

  public Long getId() {
    return id;
  }

  public String getSourceId() {
    return sourceId;
  }

  public String getCityCode() {
    return cityCode;
  }

  public String getName() {
    return name;
  }

  public String getNameAlt() {
    return nameAlt;
  }

  public PlaceGroup getPlaceGroup() {
    return placeGroup;
  }

  public String getCategory() {
    return category;
  }

  public String getCategoryPath() {
    return categoryPath;
  }

  public double getLatitude() {
    return latitude;
  }

  public double getLongitude() {
    return longitude;
  }

  public float getConfidence() {
    return confidence;
  }

  public short getSourceCount() {
    return sourceCount;
  }

  public String getWebsite() {
    return website;
  }

  public String getAddress() {
    return address;
  }

  public String getDataRelease() {
    return dataRelease;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
