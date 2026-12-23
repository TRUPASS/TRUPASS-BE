package com.trupass.core.domain.trip.entity;

import com.trupass.core.domain.trip.event.DepartureReminderEvent.Timing;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** 출발 전 안내를 보냈다는 기록(V34). 새 행은 {@code TripReminderRepository#markReminded}로만 넣는다. */
@Entity
@Immutable
@Table(name = "trip_reminders")
public class TripReminder {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private Timing timing;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected TripReminder() {}
}
