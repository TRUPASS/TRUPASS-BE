package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 숙소 후보 하나. AI에게 넘긴 후보만 저장한다(S1, S2 …). 금액은 전체 숙박 기간·전체 인원 기준이다. */
@Entity
@Table(name = "search_stay_offers")
public class SearchStayOffer {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "candidate_key", nullable = false, length = 8)
  private String candidateKey;

  @Column(nullable = false, length = 32)
  private String source;

  @Column(name = "hotel_id", nullable = false, length = 64)
  private String hotelId;

  @Column(name = "external_offer_id", nullable = false, columnDefinition = "TEXT")
  private String externalOfferId;

  @Column(name = "hotel_name", nullable = false, length = 200)
  private String hotelName;

  private Integer stars;

  @Column(name = "review_score", precision = 3, scale = 1)
  private BigDecimal reviewScore;

  @Column(name = "review_count")
  private Integer reviewCount;

  @Column(length = 300)
  private String address;

  private Double latitude;

  private Double longitude;

  @Column(name = "room_type", length = 200)
  private String roomType;

  /** RO(식사 없음), BB(조식) 같은 공급사 식사 코드. */
  @Column(name = "board_type", length = 16)
  private String boardType;

  @Column(name = "board_name", length = 100)
  private String boardName;

  private Boolean refundable;

  @Column(nullable = false)
  private int nights;

  @Column(name = "price_amount", nullable = false)
  private long priceAmount;

  @Column(name = "price_currency", nullable = false, length = 3)
  private String priceCurrency;

  @Column(name = "price_krw", nullable = false)
  private long priceKrw;

  @Column(name = "fetched_at", nullable = false)
  private Instant fetchedAt;

  /** 체크인 날짜(가는 편 도착일). V5로 저장된 후보는 null. */
  @Column(name = "checkin_date")
  private LocalDate checkinDate;

  /** 체크아웃 날짜(오는 편 출발일). */
  @Column(name = "checkout_date")
  private LocalDate checkoutDate;

  @Column(name = "photo_url", length = 500)
  private String photoUrl;

  /** 이 시각까지 취소하면 전액 환불. 환불 불가이거나 모르면 null. */
  @Column(name = "free_cancel_until")
  private Instant freeCancelUntil;

  protected SearchStayOffer() {}

  public SearchStayOffer(
      Long searchVersionId,
      String candidateKey,
      String source,
      String hotelId,
      String externalOfferId,
      String hotelName,
      Integer stars,
      BigDecimal reviewScore,
      Integer reviewCount,
      String address,
      Double latitude,
      Double longitude,
      String roomType,
      String boardType,
      String boardName,
      Boolean refundable,
      int nights,
      long priceAmount,
      String priceCurrency,
      long priceKrw,
      Instant fetchedAt) {
    this.searchVersionId = searchVersionId;
    this.candidateKey = candidateKey;
    this.source = source;
    this.hotelId = hotelId;
    this.externalOfferId = externalOfferId;
    this.hotelName = hotelName;
    this.stars = stars;
    this.reviewScore = reviewScore;
    this.reviewCount = reviewCount;
    this.address = address;
    this.latitude = latitude;
    this.longitude = longitude;
    this.roomType = roomType;
    this.boardType = boardType;
    this.boardName = boardName;
    this.refundable = refundable;
    this.nights = nights;
    this.priceAmount = priceAmount;
    this.priceCurrency = priceCurrency;
    this.priceKrw = priceKrw;
    this.fetchedAt = fetchedAt;
  }

  /** 조식이 포함되는지. 식사 코드를 모르거나 RO(식사 없음)이면 false. */
  public boolean isBreakfastIncluded() {
    return boardType != null && !boardType.isBlank() && !"RO".equalsIgnoreCase(boardType);
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public String getCandidateKey() {
    return candidateKey;
  }

  public String getSource() {
    return source;
  }

  public String getHotelId() {
    return hotelId;
  }

  public String getExternalOfferId() {
    return externalOfferId;
  }

  public String getHotelName() {
    return hotelName;
  }

  public Integer getStars() {
    return stars;
  }

  public BigDecimal getReviewScore() {
    return reviewScore;
  }

  public Integer getReviewCount() {
    return reviewCount;
  }

  public String getAddress() {
    return address;
  }

  public Double getLatitude() {
    return latitude;
  }

  public Double getLongitude() {
    return longitude;
  }

  public String getRoomType() {
    return roomType;
  }

  public String getBoardType() {
    return boardType;
  }

  public String getBoardName() {
    return boardName;
  }

  public Boolean getRefundable() {
    return refundable;
  }

  public int getNights() {
    return nights;
  }

  public long getPriceAmount() {
    return priceAmount;
  }

  public String getPriceCurrency() {
    return priceCurrency;
  }

  public long getPriceKrw() {
    return priceKrw;
  }

  public Instant getFetchedAt() {
    return fetchedAt;
  }

  public LocalDate getCheckinDate() {
    return checkinDate;
  }

  public LocalDate getCheckoutDate() {
    return checkoutDate;
  }

  public String getPhotoUrl() {
    return photoUrl;
  }

  public Instant getFreeCancelUntil() {
    return freeCancelUntil;
  }

  /** 숙박 날짜를 적는다. 같은 호텔이라도 날짜가 다르면 다른 후보다. */
  public void schedule(LocalDate checkinDate, LocalDate checkoutDate) {
    this.checkinDate = checkinDate;
    this.checkoutDate = checkoutDate;
  }

  /** 대표 사진과 무료 취소 기한. 출처가 주지 않으면 null. */
  public void recordDetails(String photoUrl, Instant freeCancelUntil) {
    this.photoUrl = photoUrl;
    this.freeCancelUntil = freeCancelUntil;
  }
}
