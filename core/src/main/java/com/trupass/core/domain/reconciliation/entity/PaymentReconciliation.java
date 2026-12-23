package com.trupass.core.domain.reconciliation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import org.hibernate.annotations.Immutable;

/** 하루(한국 시간)의 결제사 기록과 원장을 맞춰 본 결과. 결제사마다 하루 한 줄이다. */
@Entity
@Immutable
@Table(name = "payment_reconciliations")
public class PaymentReconciliation {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 16)
  private String provider;

  @Column(nullable = false)
  private LocalDate day;

  @Column(name = "checked_orders", nullable = false)
  private int checkedOrders;

  @Column(name = "unknown_payments", nullable = false)
  private int unknownPayments;

  @Column(nullable = false)
  private int differences;

  @Column(name = "checked_at", nullable = false)
  private Instant checkedAt;

  protected PaymentReconciliation() {}

  public PaymentReconciliation(
      String provider,
      LocalDate day,
      int checkedOrders,
      int unknownPayments,
      int differences,
      Instant checkedAt) {
    this.provider = provider;
    this.day = day;
    this.checkedOrders = checkedOrders;
    this.unknownPayments = unknownPayments;
    this.differences = differences;
    this.checkedAt = checkedAt;
  }

  public LocalDate getDay() {
    return day;
  }
}
