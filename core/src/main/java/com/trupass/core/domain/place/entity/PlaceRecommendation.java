package com.trupass.core.domain.place.entity;

import com.trupass.core.domain.place.entity.enums.PlaceSelectedBy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;

/**
 * 장소 추천 한 번. 검색 버전마다 여러 번 만들 수 있고(장소 화면의 수정 요청) 화면은 가장 최근 것을 읽는다. 숙소 이름·좌표는 만들 때 고른 조합의 숙소 값이다. 좌표는
 * 공급사가 준 것만 적고, Google Places로 찾은 좌표는 적지 않아 {@code null}이다(약관상 30일까지만 저장할 수 있다).
 */
@Entity
@Table(name = "place_recommendations")
public class PlaceRecommendation {
  private static final String LINE = "\n";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  /** 같은 검색 버전 안에서 1부터 늘어나는 번호. */
  @Column(name = "recommendation_no", nullable = false)
  private int recommendationNo;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(name = "hotel_name", nullable = false, length = 200)
  private String hotelName;

  @Column(name = "hotel_address", length = 300)
  private String hotelAddress;

  /** 공급사가 준 숙소 위도. Google Places로 찾았으면 {@code null}이다. */
  private Double latitude;

  /** 공급사가 준 숙소 경도. Google Places로 찾았으면 {@code null}이다. */
  private Double longitude;

  @Column(name = "city_code", nullable = false, length = 3)
  private String cityCode;

  /** 숙소 주변 동네 이름(현지 표기, 예: 上野). */
  @Column(length = 50)
  private String area;

  /** 동네 이름의 한국어 표기(AI, 예: 우에노). */
  @Column(name = "area_ko", length = 50)
  private String areaKo;

  /** 새 검색 화면에서 적은 체험 문장. */
  @Column(name = "request_text", length = 500)
  private String requestText;

  /** 이 추천을 만든 수정 요청. 첫 추천이면 {@code null}. */
  @Column(name = "revision_request", length = 300)
  private String revisionRequest;

  /** 이번에 적용한 수정 요청(오래된 것부터, 줄바꿈으로 이음). 앞서 보낸 수정 요청이 이어 붙는다. */
  @Column(columnDefinition = "TEXT")
  private String revisions;

  /** AI가 요청을 나눈 구절(줄바꿈으로 이음). */
  @Column(columnDefinition = "TEXT")
  private String phrases;

  @Enumerated(EnumType.STRING)
  @Column(name = "selected_by", nullable = false, length = 8)
  private PlaceSelectedBy selectedBy;

  /** 웹 근거 엔진(searxng | tavily | exa | mock). */
  @Column(nullable = false, length = 20)
  private String engine;

  /** 웹 검색·AI 선정 안내 문장(줄바꿈으로 이음). 후기 검색 안내는 {@link #reviewFailures}로 보여 줄 때 만든다. */
  @Column(columnDefinition = "TEXT")
  private String notices;

  @Column(name = "data_release", nullable = false, length = 32)
  private String dataRelease;

  @Column(name = "prompt_tokens")
  private Integer promptTokens;

  @Column(name = "output_tokens")
  private Integer outputTokens;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /** 표시 전용 후기를 찾은 시각. */
  @Column(name = "reviews_fetched_at")
  private Instant reviewsFetchedAt;

  /** 그때 후기 검색에 실패한 장소 수. */
  @Column(name = "review_failures", nullable = false)
  private int reviewFailures;

  /** 후기를 다시 찾을 시각. */
  @Column(name = "reviews_expire_at", nullable = false)
  private Instant reviewsExpireAt;

  protected PlaceRecommendation() {}

  public PlaceRecommendation(
      Long searchVersionId,
      int recommendationNo,
      Long stayOfferId,
      String hotelName,
      String hotelAddress,
      Double latitude,
      Double longitude,
      String cityCode,
      String area,
      String areaKo,
      String requestText,
      String revisionRequest,
      List<String> revisions,
      List<String> phrases,
      PlaceSelectedBy selectedBy,
      String engine,
      List<String> notices,
      String dataRelease,
      Integer promptTokens,
      Integer outputTokens,
      Instant createdAt,
      Instant reviewsFetchedAt,
      int reviewFailures,
      Instant reviewsExpireAt) {
    this.searchVersionId = searchVersionId;
    this.recommendationNo = recommendationNo;
    this.stayOfferId = stayOfferId;
    this.hotelName = hotelName;
    this.hotelAddress = hotelAddress;
    this.latitude = latitude;
    this.longitude = longitude;
    this.cityCode = cityCode;
    this.area = area;
    this.areaKo = areaKo;
    this.requestText = requestText;
    this.revisionRequest = revisionRequest;
    this.revisions = join(revisions);
    this.phrases = join(phrases);
    this.selectedBy = selectedBy;
    this.engine = engine;
    this.notices = join(notices);
    this.dataRelease = dataRelease;
    this.promptTokens = promptTokens;
    this.outputTokens = outputTokens;
    this.createdAt = createdAt;
    this.reviewsFetchedAt = reviewsFetchedAt;
    this.reviewFailures = reviewFailures;
    this.reviewsExpireAt = reviewsExpireAt;
  }

  private static String join(List<String> lines) {
    return lines == null || lines.isEmpty() ? null : String.join(LINE, lines);
  }

  private static List<String> split(String text) {
    return text == null || text.isEmpty() ? List.of() : List.of(text.split(LINE));
  }

  /** 후기를 다시 찾았다. */
  public void reviewsFetched(Instant fetchedAt, int failures, Instant expireAt) {
    this.reviewsFetchedAt = fetchedAt;
    this.reviewFailures = failures;
    this.reviewsExpireAt = expireAt;
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public int getRecommendationNo() {
    return recommendationNo;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public String getHotelName() {
    return hotelName;
  }

  public String getHotelAddress() {
    return hotelAddress;
  }

  public Double getLatitude() {
    return latitude;
  }

  public Double getLongitude() {
    return longitude;
  }

  public String getCityCode() {
    return cityCode;
  }

  public String getArea() {
    return area;
  }

  public String getAreaKo() {
    return areaKo;
  }

  public String getRequestText() {
    return requestText;
  }

  public String getRevisionRequest() {
    return revisionRequest;
  }

  public List<String> getRevisions() {
    return split(revisions);
  }

  public List<String> getPhrases() {
    return split(phrases);
  }

  public PlaceSelectedBy getSelectedBy() {
    return selectedBy;
  }

  public String getEngine() {
    return engine;
  }

  public List<String> getNotices() {
    return split(notices);
  }

  public String getDataRelease() {
    return dataRelease;
  }

  public Integer getPromptTokens() {
    return promptTokens;
  }

  public Integer getOutputTokens() {
    return outputTokens;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getReviewsFetchedAt() {
    return reviewsFetchedAt;
  }

  public int getReviewFailures() {
    return reviewFailures;
  }

  public Instant getReviewsExpireAt() {
    return reviewsExpireAt;
  }
}
