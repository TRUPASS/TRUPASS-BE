package com.trupass.core.domain.checkout.entity;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.hibernate.annotations.Immutable;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Persistable;

/** 주문한 여행. 초안을 만들 때 복사해 두고 바꾸지 않는다. 검색에서 조합을 바꿔도 예약한 여행은 그대로 보인다. */
@Entity
@Immutable
@Table(name = "checkout_trips")
public class CheckoutTrip implements Persistable<Long> {

  /**
   * 항공 한 구간. 시각은 공항 현지 시각이다.
   *
   * @param flightNo 편명. 경유면 쉼표로 잇는다. 모르면 null
   */
  @Embeddable
  public record Leg(
      @Nullable String flightNo,
      String origin,
      String destination,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      @Nullable Integer durationMinutes,
      Integer stops) {}

  /** 숙소. 날짜는 숙소 현지 날짜다. */
  @Embeddable
  public record Stay(
      String hotelName,
      @Nullable String roomType,
      @Column(name = "hotel_address") @Nullable String address,
      @Column(name = "hotel_latitude") @Nullable Double latitude,
      @Column(name = "hotel_longitude") @Nullable Double longitude,
      Boolean breakfastIncluded,
      LocalDate checkIn,
      LocalDate checkOut) {}

  /** 주문. 주문마다 하나다. */
  @Id
  @Column(name = "checkout_id")
  private Long checkoutId;

  /** 추천 장소를 찾는 데 쓴다. */
  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(name = "destination_city_code", length = 3)
  private @Nullable String destinationCityCode;

  @Column(name = "destination_name", length = 100)
  private @Nullable String destinationName;

  /** 출발 도시와 도착 도시가 같은 나라인지. 모르면 false(해외로 본다). */
  @Column(nullable = false)
  private boolean domestic;

  @Column(name = "start_date", nullable = false)
  private LocalDate startDate;

  @Column(name = "end_date", nullable = false)
  private LocalDate endDate;

  @Column(nullable = false)
  private int nights;

  @Column(name = "traveler_count", nullable = false)
  private int travelerCount;

  @Column(name = "airline_name", nullable = false, length = 100)
  private String airlineName;

  @Column(name = "cabin_class", nullable = false, length = 16)
  private String cabinClass;

  @Embedded
  @AttributeOverride(name = "flightNo", column = @Column(name = "outbound_flight_no"))
  @AttributeOverride(name = "origin", column = @Column(name = "outbound_origin"))
  @AttributeOverride(name = "destination", column = @Column(name = "outbound_destination"))
  @AttributeOverride(name = "departingAt", column = @Column(name = "outbound_departing_at"))
  @AttributeOverride(name = "arrivingAt", column = @Column(name = "outbound_arriving_at"))
  @AttributeOverride(name = "durationMinutes", column = @Column(name = "outbound_duration_minutes"))
  @AttributeOverride(name = "stops", column = @Column(name = "outbound_stops"))
  private Leg outbound;

  /** 오는 편. 편도면 null. */
  @Embedded
  @AttributeOverride(name = "flightNo", column = @Column(name = "inbound_flight_no"))
  @AttributeOverride(name = "origin", column = @Column(name = "inbound_origin"))
  @AttributeOverride(name = "destination", column = @Column(name = "inbound_destination"))
  @AttributeOverride(name = "departingAt", column = @Column(name = "inbound_departing_at"))
  @AttributeOverride(name = "arrivingAt", column = @Column(name = "inbound_arriving_at"))
  @AttributeOverride(name = "durationMinutes", column = @Column(name = "inbound_duration_minutes"))
  @AttributeOverride(name = "stops", column = @Column(name = "inbound_stops"))
  private @Nullable Leg inbound;

  @Embedded private Stay stay;

  /** 결제할 때의 카드. */
  @Column(name = "card_company", nullable = false, length = 64)
  private String cardCompany;

  @Column(name = "card_last4", nullable = false, length = 4)
  private String cardLast4;

  protected CheckoutTrip() {}

  public CheckoutTrip(
      Long checkoutId,
      Long searchVersionId,
      Long stayOfferId,
      @Nullable String destinationCityCode,
      @Nullable String destinationName,
      boolean domestic,
      int nights,
      int travelerCount,
      String airlineName,
      String cabinClass,
      Leg outbound,
      @Nullable Leg inbound,
      Stay stay,
      String cardCompany,
      String cardLast4) {
    this.checkoutId = checkoutId;
    this.searchVersionId = searchVersionId;
    this.stayOfferId = stayOfferId;
    this.destinationCityCode = destinationCityCode;
    this.destinationName = destinationName;
    this.domestic = domestic;
    this.startDate = outbound.departingAt().toLocalDate();
    this.endDate = inbound == null ? stay.checkOut() : inbound.arrivingAt().toLocalDate();
    this.nights = nights;
    this.travelerCount = travelerCount;
    this.airlineName = airlineName;
    this.cabinClass = cabinClass;
    this.outbound = outbound;
    this.inbound = inbound;
    this.stay = stay;
    this.cardCompany = cardCompany;
    this.cardLast4 = cardLast4;
  }

  @Override
  public Long getId() {
    return checkoutId;
  }

  /** 번호를 직접 정해 넣는다. 고치는 일이 없으므로 저장은 늘 새 행이다(먼저 조회하지 않게 한다). */
  @Override
  public boolean isNew() {
    return true;
  }

  /** 화면과 문서에 쓰는 여행 이름. 예: "도쿄 3박 4일". 도시를 모르면 숙소 이름을 쓴다. */
  public String title() {
    String place = destinationName == null ? stay.hotelName() : destinationName;
    long days = ChronoUnit.DAYS.between(startDate, endDate) + 1;
    return place + " " + nights + "박 " + days + "일";
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public @Nullable String getDestinationCityCode() {
    return destinationCityCode;
  }

  public @Nullable String getDestinationName() {
    return destinationName;
  }

  public boolean isDomestic() {
    return domestic;
  }

  /** 그날(한국 날짜) 취소할 수 있는가. 출발 전날까지다. */
  public boolean cancellableOn(LocalDate today) {
    return today.isBefore(startDate);
  }

  public LocalDate getStartDate() {
    return startDate;
  }

  public LocalDate getEndDate() {
    return endDate;
  }

  public int getNights() {
    return nights;
  }

  public int getTravelerCount() {
    return travelerCount;
  }

  public String getAirlineName() {
    return airlineName;
  }

  public String getCabinClass() {
    return cabinClass;
  }

  public Leg getOutbound() {
    return outbound;
  }

  public @Nullable Leg getInbound() {
    return inbound;
  }

  public Stay getStay() {
    return stay;
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public String getCardCompany() {
    return cardCompany;
  }

  public String getCardLast4() {
    return cardLast4;
  }
}
