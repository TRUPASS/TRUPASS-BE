package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 결과 화면에서 항공 하나를 펼쳤을 때 보이는 숙소 순위(1–3). 숙소 날짜는 그 항공 일정에 맞춘 것이다.
 *
 * <p>일정이 같은 항공끼리는 같은 숙소 후보를 가리킬 수 있다.
 */
@Entity
@Table(name = "search_flight_stays")
public class SearchFlightStay {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "flight_offer_id", nullable = false)
  private Long flightOfferId;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(name = "stay_rank", nullable = false)
  private int stayRank;

  /** {@code TOP_RATED}·{@code CHEAPEST} 등. 없으면 null. */
  @Column(length = 16)
  private String tag;

  protected SearchFlightStay() {}

  public SearchFlightStay(
      Long searchVersionId, Long flightOfferId, Long stayOfferId, int stayRank, String tag) {
    this.searchVersionId = searchVersionId;
    this.flightOfferId = flightOfferId;
    this.stayOfferId = stayOfferId;
    this.stayRank = stayRank;
    this.tag = tag;
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public Long getFlightOfferId() {
    return flightOfferId;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public int getStayRank() {
    return stayRank;
  }

  public String getTag() {
    return tag;
  }
}
