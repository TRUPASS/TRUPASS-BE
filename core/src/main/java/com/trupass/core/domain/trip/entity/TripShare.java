package com.trupass.core.domain.trip.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** 여행 일정 공유 링크(V36). 새 행은 {@code TripShareRepository#create}로만 넣는다. */
@Entity
@Immutable
@Table(name = "trip_shares")
public class TripShare {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(nullable = false, length = 43)
  private String token;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected TripShare() {}

  public Long getCheckoutId() {
    return checkoutId;
  }

  public Long getUserId() {
    return userId;
  }

  public String getToken() {
    return token;
  }
}
