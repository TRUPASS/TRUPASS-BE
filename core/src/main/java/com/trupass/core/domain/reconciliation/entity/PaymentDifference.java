package com.trupass.core.domain.reconciliation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** 결제사와 원장의 금액이 다른 주문. 주문마다 한 줄이고, 뒤에 맞으면 {@code resolvedAt}을 적는다. */
@Entity
@Table(name = "payment_differences")
public class PaymentDifference {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false, updatable = false)
  private Long checkoutId;

  @Column(nullable = false, length = 16)
  private String provider;

  /** 처음(풀린 뒤 다시 어긋났으면 다시) 찾은 날의 대사 날짜. */
  @Column(nullable = false)
  private LocalDate day;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "payment_ids", nullable = false, length = 200)
  private List<String> paymentIds;

  @Column(name = "pg_paid", nullable = false)
  private long pgPaid;

  @Column(name = "pg_refunded", nullable = false)
  private long pgRefunded;

  @Column(name = "ledger_paid", nullable = false)
  private long ledgerPaid;

  @Column(name = "ledger_refunded", nullable = false)
  private long ledgerRefunded;

  @Column(name = "found_at", nullable = false)
  private Instant foundAt;

  @Column(name = "checked_at", nullable = false)
  private Instant checkedAt;

  @Column(name = "resolved_at")
  private @Nullable Instant resolvedAt;

  protected PaymentDifference() {}

  public PaymentDifference(
      Long checkoutId, String provider, LocalDate day, OrderAmounts amounts, Instant now) {
    this.checkoutId = checkoutId;
    this.provider = provider;
    found(day, amounts, now);
  }

  /** 다시 어긋났거나 아직 어긋나 있다. 열려 있던 것이면 처음 찾은 때를 그대로 둔다. */
  public void foundAgain(LocalDate day, OrderAmounts amounts, Instant now) {
    if (resolvedAt != null) {
      found(day, amounts, now);
    } else {
      apply(amounts, now);
    }
  }

  private void found(LocalDate day, OrderAmounts amounts, Instant now) {
    this.day = day;
    this.foundAt = now;
    this.resolvedAt = null;
    apply(amounts, now);
  }

  /** 다시 맞춰 봤다. 금액이 같아졌으면 풀린 것으로 적는다. */
  public void checked(OrderAmounts amounts, Instant now) {
    apply(amounts, now);
  }

  private void apply(OrderAmounts amounts, Instant now) {
    this.paymentIds = List.copyOf(amounts.paymentIds());
    this.pgPaid = amounts.pgPaid();
    this.pgRefunded = amounts.pgRefunded();
    this.ledgerPaid = amounts.ledgerPaid();
    this.ledgerRefunded = amounts.ledgerRefunded();
    this.checkedAt = now;
    if (amounts.matches()) {
      this.resolvedAt = now;
    }
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public List<String> getPaymentIds() {
    return paymentIds;
  }

  public long getPgPaid() {
    return pgPaid;
  }

  public long getPgRefunded() {
    return pgRefunded;
  }

  public long getLedgerPaid() {
    return ledgerPaid;
  }

  public long getLedgerRefunded() {
    return ledgerRefunded;
  }

  public Instant getFoundAt() {
    return foundAt;
  }

  public @Nullable Instant getResolvedAt() {
    return resolvedAt;
  }
}
