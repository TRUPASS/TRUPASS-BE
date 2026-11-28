package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** AI가 고른 추천 조합 하나(최대 3개). 합계와 예산 안인지는 core가 후보 금액으로 계산한 값이다. */
@Entity
@Table(name = "search_options")
public class SearchOption {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "option_rank", nullable = false)
  private int rank;

  @Column(name = "flight_offer_id", nullable = false)
  private Long flightOfferId;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(length = 200)
  private String title;

  @Column(columnDefinition = "TEXT")
  private String reason;

  @Column(name = "total_krw", nullable = false)
  private long totalKrw;

  /** 예산이 없으면 null. */
  @Column(name = "within_budget")
  private Boolean withinBudget;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected SearchOption() {}

  public SearchOption(
      Long searchVersionId,
      int rank,
      Long flightOfferId,
      Long stayOfferId,
      String title,
      String reason,
      long totalKrw,
      Boolean withinBudget,
      Instant createdAt) {
    this.searchVersionId = searchVersionId;
    this.rank = rank;
    this.flightOfferId = flightOfferId;
    this.stayOfferId = stayOfferId;
    this.title = title;
    this.reason = reason;
    this.totalKrw = totalKrw;
    this.withinBudget = withinBudget;
    this.createdAt = createdAt;
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public int getRank() {
    return rank;
  }

  public Long getFlightOfferId() {
    return flightOfferId;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public String getTitle() {
    return title;
  }

  public String getReason() {
    return reason;
  }

  public long getTotalKrw() {
    return totalKrw;
  }

  public Boolean getWithinBudget() {
    return withinBudget;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
