package com.trupass.core.domain.checkout.entity;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStepStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 주문 단계 한 번. 멱등키는 만들 때 정하고 바꾸지 않는다. 재시도와 재개, 되돌릴 때 결과 확인 모두 같은 키로 부른다.
 *
 * <p>{@code outcomeUnknown}이면 시간 초과 등으로 상대가 처리했는지 모르는 실패다. 되돌릴 때 같은 키로 다시 물어 처리된 것이면 그 결과를 되돌린다.
 */
@Entity
@Table(name = "checkout_steps")
public class CheckoutStep {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Column(nullable = false)
  private int seq;

  @Enumerated(EnumType.STRING)
  @Column(name = "step_type", nullable = false, length = 16)
  private CheckoutStepType type;

  /** COLLECT는 항목이 없다. */
  @Column(name = "item_id")
  private Long itemId;

  /** COLLECT는 {@code trupass}. */
  @Column(name = "merchant_id", nullable = false, length = 32)
  private String merchantId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 24)
  private CheckoutStepStatus status;

  @Column(name = "idempotency_key", nullable = false, length = 200)
  private String idempotencyKey;

  @Column(nullable = false)
  private long amount;

  /** hold id(HOLD · PAY) · 예약 번호(CONFIRM) · PG 결제 키(COLLECT). */
  @Column(name = "external_id", length = 200)
  private String externalId;

  @Column(nullable = false)
  private int attempts;

  @Column(name = "error_code", length = 32)
  private String errorCode;

  @Column(name = "outcome_unknown", nullable = false)
  private boolean outcomeUnknown;

  @Column(name = "compensation_attempts", nullable = false)
  private int compensationAttempts;

  @Column(name = "compensation_error", length = 32)
  private String compensationError;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected CheckoutStep() {}

  public CheckoutStep(
      Long checkoutId,
      int seq,
      CheckoutStepType type,
      Long itemId,
      String merchantId,
      String idempotencyKey,
      long amount,
      Instant now) {
    this.checkoutId = checkoutId;
    this.seq = seq;
    this.type = type;
    this.itemId = itemId;
    this.merchantId = merchantId;
    this.idempotencyKey = idempotencyKey;
    this.amount = amount;
    this.status = CheckoutStepStatus.PENDING;
    this.updatedAt = now;
  }

  public void attempted(Instant now) {
    this.attempts++;
    this.updatedAt = now;
  }

  public void succeeded(String externalId, Instant now) {
    this.status = CheckoutStepStatus.SUCCEEDED;
    this.externalId = externalId;
    this.errorCode = null;
    this.outcomeUnknown = false;
    this.updatedAt = now;
  }

  public void failed(String errorCode, boolean outcomeUnknown, Instant now) {
    this.status = CheckoutStepStatus.FAILED;
    this.errorCode = errorCode;
    this.outcomeUnknown = outcomeUnknown;
    this.updatedAt = now;
  }

  /** 되돌릴 때 같은 멱등키로 다시 물어 상대가 처리했던 것을 알았다. */
  public void resolvedAsSucceeded(String externalId, Instant now) {
    succeeded(externalId, now);
  }

  public void compensationAttempted(Instant now) {
    this.compensationAttempts++;
    this.updatedAt = now;
  }

  public void compensated(Instant now) {
    this.status = CheckoutStepStatus.COMPENSATED;
    this.compensationError = null;
    this.updatedAt = now;
  }

  public void compensationFailed(String errorCode, Instant now) {
    this.status = CheckoutStepStatus.COMPENSATION_FAILED;
    this.compensationError = errorCode;
    this.updatedAt = now;
  }

  public Long getId() {
    return id;
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public int getSeq() {
    return seq;
  }

  public CheckoutStepType getType() {
    return type;
  }

  public Long getItemId() {
    return itemId;
  }

  public String getMerchantId() {
    return merchantId;
  }

  public CheckoutStepStatus getStatus() {
    return status;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public long getAmount() {
    return amount;
  }

  public String getExternalId() {
    return externalId;
  }

  public int getAttempts() {
    return attempts;
  }

  public String getErrorCode() {
    return errorCode;
  }

  public boolean isOutcomeUnknown() {
    return outcomeUnknown;
  }

  public int getCompensationAttempts() {
    return compensationAttempts;
  }

  public String getCompensationError() {
    return compensationError;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
