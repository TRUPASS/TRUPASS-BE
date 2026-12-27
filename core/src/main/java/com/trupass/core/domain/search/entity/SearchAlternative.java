package com.trupass.core.domain.search.entity;

import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 예산 안 조합이 없을 때 날짜를 바꿔 찾은 대안 하나. 합계는 core가 후보 금액으로 계산한 값이고 항상 예산 안이다. */
@Entity
@Table(name = "search_alternatives")
public class SearchAlternative {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "alternative_rank", nullable = false)
  private int rank;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 32)
  private AlternativeKind kind;

  @Column(name = "flight_offer_id", nullable = false)
  private Long flightOfferId;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(name = "total_krw", nullable = false)
  private long totalKrw;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected SearchAlternative() {}

  public SearchAlternative(
      Long searchVersionId,
      int rank,
      AlternativeKind kind,
      Long flightOfferId,
      Long stayOfferId,
      long totalKrw,
      Instant createdAt) {
    this.searchVersionId = searchVersionId;
    this.rank = rank;
    this.kind = kind;
    this.flightOfferId = flightOfferId;
    this.stayOfferId = stayOfferId;
    this.totalKrw = totalKrw;
    this.createdAt = createdAt;
  }

  public Long getId() {
    return id;
  }

  public int getRank() {
    return rank;
  }

  public AlternativeKind getKind() {
    return kind;
  }

  public Long getFlightOfferId() {
    return flightOfferId;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public long getTotalKrw() {
    return totalKrw;
  }
}
