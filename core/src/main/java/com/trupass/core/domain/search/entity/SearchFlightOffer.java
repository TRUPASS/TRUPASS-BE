package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 항공 후보 하나. AI에게 넘긴 후보만 저장한다(F1, F2 …).
 *
 * <p>금액은 원래 통화의 최소 단위 정수와 원화 환산값을 같이 둔다. 출발·도착 시각은 공항 현지 시각이다. 편도면 inbound 칸이 모두 비어 있다.
 */
@Entity
@Table(name = "search_flight_offers")
public class SearchFlightOffer {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "candidate_key", nullable = false, length = 8)
  private String candidateKey;

  @Column(nullable = false, length = 32)
  private String source;

  @Column(name = "external_offer_id", nullable = false, columnDefinition = "TEXT")
  private String externalOfferId;

  @Column(name = "airline_code", length = 3)
  private String airlineCode;

  @Column(name = "airline_name", nullable = false, length = 100)
  private String airlineName;

  @Column(name = "cabin_class", nullable = false, length = 16)
  private String cabinClass;

  @Column(name = "passenger_count", nullable = false)
  private int passengerCount;

  @Column(name = "price_amount", nullable = false)
  private long priceAmount;

  @Column(name = "price_currency", nullable = false, length = 3)
  private String priceCurrency;

  @Column(name = "price_krw", nullable = false)
  private long priceKrw;

  @Column(name = "outbound_origin", nullable = false, length = 3)
  private String outboundOrigin;

  @Column(name = "outbound_destination", nullable = false, length = 3)
  private String outboundDestination;

  @Column(name = "outbound_departing_at", nullable = false)
  private LocalDateTime outboundDepartingAt;

  @Column(name = "outbound_arriving_at", nullable = false)
  private LocalDateTime outboundArrivingAt;

  @Column(name = "outbound_duration_minutes")
  private Integer outboundDurationMinutes;

  @Column(name = "outbound_stops", nullable = false)
  private int outboundStops;

  @Column(name = "outbound_flight_numbers", nullable = false, length = 100)
  private String outboundFlightNumbers;

  @Column(name = "inbound_origin", length = 3)
  private String inboundOrigin;

  @Column(name = "inbound_destination", length = 3)
  private String inboundDestination;

  @Column(name = "inbound_departing_at")
  private LocalDateTime inboundDepartingAt;

  @Column(name = "inbound_arriving_at")
  private LocalDateTime inboundArrivingAt;

  @Column(name = "inbound_duration_minutes")
  private Integer inboundDurationMinutes;

  @Column(name = "inbound_stops")
  private Integer inboundStops;

  @Column(name = "inbound_flight_numbers", length = 100)
  private String inboundFlightNumbers;

  @Column(name = "expires_at")
  private Instant expiresAt;

  @Column(name = "fetched_at", nullable = false)
  private Instant fetchedAt;

  /** 결과 화면 순위(1–3). 순위에 들지 못한 후보와 V5로 저장된 후보는 null. */
  @Column(name = "result_rank")
  private Integer resultRank;

  /** {@code RECOMMENDED}(1순위) 또는 {@code CHEAPEST}(1순위가 아닌 최저가). 없으면 null. */
  @Column(length = 16)
  private String tag;

  /** 요청 일정과 얼마나 맞는지 한 줄(예: "요청한 12월 18일 오전 09:10 출발"). */
  @Column(name = "fit_text", length = 200)
  private String fitText;

  /** 1인 위탁 수하물 개수. 구간마다 다르면 가장 적은 값, 모르면 null. */
  @Column(name = "checked_bags")
  private Integer checkedBags;

  protected SearchFlightOffer() {}

  /** 한 방향 구간. 편도의 오는 편은 null로 넘긴다. */
  public record Leg(
      String origin,
      String destination,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      Integer durationMinutes,
      int stops,
      String flightNumbers) {}

  public SearchFlightOffer(
      Long searchVersionId,
      String candidateKey,
      String source,
      String externalOfferId,
      String airlineCode,
      String airlineName,
      String cabinClass,
      int passengerCount,
      long priceAmount,
      String priceCurrency,
      long priceKrw,
      Leg outbound,
      Leg inbound,
      Instant expiresAt,
      Instant fetchedAt) {
    this.searchVersionId = searchVersionId;
    this.candidateKey = candidateKey;
    this.source = source;
    this.externalOfferId = externalOfferId;
    this.airlineCode = airlineCode;
    this.airlineName = airlineName;
    this.cabinClass = cabinClass;
    this.passengerCount = passengerCount;
    this.priceAmount = priceAmount;
    this.priceCurrency = priceCurrency;
    this.priceKrw = priceKrw;
    this.outboundOrigin = outbound.origin();
    this.outboundDestination = outbound.destination();
    this.outboundDepartingAt = outbound.departingAt();
    this.outboundArrivingAt = outbound.arrivingAt();
    this.outboundDurationMinutes = outbound.durationMinutes();
    this.outboundStops = outbound.stops();
    this.outboundFlightNumbers = outbound.flightNumbers();
    if (inbound != null) {
      this.inboundOrigin = inbound.origin();
      this.inboundDestination = inbound.destination();
      this.inboundDepartingAt = inbound.departingAt();
      this.inboundArrivingAt = inbound.arrivingAt();
      this.inboundDurationMinutes = inbound.durationMinutes();
      this.inboundStops = inbound.stops();
      this.inboundFlightNumbers = inbound.flightNumbers();
    }
    this.expiresAt = expiresAt;
    this.fetchedAt = fetchedAt;
  }

  public Leg getOutbound() {
    return new Leg(
        outboundOrigin,
        outboundDestination,
        outboundDepartingAt,
        outboundArrivingAt,
        outboundDurationMinutes,
        outboundStops,
        outboundFlightNumbers);
  }

  /** 편도면 null. */
  public Leg getInbound() {
    if (inboundOrigin == null) {
      return null;
    }
    return new Leg(
        inboundOrigin,
        inboundDestination,
        inboundDepartingAt,
        inboundArrivingAt,
        inboundDurationMinutes,
        inboundStops == null ? 0 : inboundStops,
        inboundFlightNumbers);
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

  public String getExternalOfferId() {
    return externalOfferId;
  }

  public String getAirlineCode() {
    return airlineCode;
  }

  public String getAirlineName() {
    return airlineName;
  }

  public String getCabinClass() {
    return cabinClass;
  }

  public int getPassengerCount() {
    return passengerCount;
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

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getFetchedAt() {
    return fetchedAt;
  }

  public Integer getResultRank() {
    return resultRank;
  }

  public String getTag() {
    return tag;
  }

  public String getFitText() {
    return fitText;
  }

  public Integer getCheckedBags() {
    return checkedBags;
  }

  /** 결과 화면 순위를 붙인다. */
  public void rank(int resultRank, String tag, String fitText) {
    this.resultRank = resultRank;
    this.tag = tag;
    this.fitText = fitText;
  }

  public void recordCheckedBags(Integer checkedBags) {
    this.checkedBags = checkedBags;
  }
}
