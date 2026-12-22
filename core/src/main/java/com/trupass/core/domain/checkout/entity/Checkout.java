package com.trupass.core.domain.checkout.entity;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 주문 한 건. 단계(HOLD → COLLECT → PAY → CONFIRM)는 {@link CheckoutStep}에 있다. */
@Entity
@Table(name = "checkouts")
public class Checkout {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** 외부 호출 멱등키에 쓰는 번호. */
  @Column(name = "public_id", nullable = false, length = 40)
  private String publicId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "payment_method_id", nullable = false)
  private Long paymentMethodId;

  /** PG 결제에 보내는 주문 이름(예: "오사카 2박 항공 · 숙소"). */
  @Column(name = "order_name", nullable = false, length = 100)
  private String orderName;

  @Column(name = "total_amount", nullable = false)
  private long totalAmount;

  @Column(nullable = false, length = 3)
  private String currency;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 24)
  private CheckoutStatus status;

  /** 실패한 단계의 에러 코드. */
  @Column(name = "failure_code", length = 32)
  private String failureCode;

  @Column(name = "lease_until")
  private Instant leaseUntil;

  /** 진행을 맡은 실행자의 토큰. 상태를 기록할 때마다 같은지 확인한다(펜싱). */
  @Column(name = "lease_owner", length = 36)
  private String leaseOwner;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected Checkout() {}

  public Checkout(
      String publicId,
      Long userId,
      Long paymentMethodId,
      String orderName,
      long totalAmount,
      String currency,
      Instant now) {
    this.publicId = publicId;
    this.userId = userId;
    this.paymentMethodId = paymentMethodId;
    this.orderName = orderName;
    this.totalAmount = totalAmount;
    this.currency = currency;
    this.status = CheckoutStatus.IN_PROGRESS;
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 앞으로 가는 단계가 실패했다. 지금부터 성공한 단계를 되돌린다. */
  public void startCompensation(String failureCode, Instant now) {
    this.status = CheckoutStatus.COMPENSATING;
    this.failureCode = failureCode;
    this.updatedAt = now;
  }

  /** 끝났다(완료 · 되돌림 · 수동 확인 필요). 잡고 있던 진행을 놓는다. */
  public void finish(CheckoutStatus status, Instant now) {
    this.status = status;
    this.leaseUntil = null;
    this.leaseOwner = null;
    this.updatedAt = now;
    this.finishedAt = now;
  }

  public void touch(Instant now) {
    this.updatedAt = now;
  }

  public boolean isRunning() {
    return status == CheckoutStatus.IN_PROGRESS || status == CheckoutStatus.COMPENSATING;
  }

  public Long getId() {
    return id;
  }

  public String getPublicId() {
    return publicId;
  }

  public Long getUserId() {
    return userId;
  }

  public Long getPaymentMethodId() {
    return paymentMethodId;
  }

  public String getOrderName() {
    return orderName;
  }

  public long getTotalAmount() {
    return totalAmount;
  }

  public String getCurrency() {
    return currency;
  }

  public CheckoutStatus getStatus() {
    return status;
  }

  public String getFailureCode() {
    return failureCode;
  }

  public Instant getLeaseUntil() {
    return leaseUntil;
  }

  public String getLeaseOwner() {
    return leaseOwner;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }
}
