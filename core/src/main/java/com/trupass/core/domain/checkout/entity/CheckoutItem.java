package com.trupass.core.domain.checkout.entity;

import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** 주문 항목(판매자마다 하나). 금액 · 이름은 주문할 때의 값이다. */
@Entity
@Table(name = "checkout_items")
public class CheckoutItem {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Column(nullable = false)
  private int seq;

  @Column(name = "merchant_id", nullable = false, length = 32)
  private String merchantId;

  @Column(name = "offer_id", nullable = false, length = 200)
  private String offerId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private OfferCategory category;

  @Column(nullable = false, length = 200)
  private String title;

  @Column(nullable = false)
  private int quantity;

  @Column(nullable = false)
  private long amount;

  /** 검색에서 본 금액. 판매자 견적({@link #amount})과 다를 수 있다. 엔진만으로 만든 주문은 비어 있다. */
  @Column(name = "searched_amount")
  private Long searchedAmount;

  /** 여행자가 항공사 · 호텔에 말하는 예약번호. 판매자가 따로 주지 않으면 비어 있고, CONFIRM 단계의 번호를 보여 준다. */
  @Column(name = "booking_reference", length = 64)
  private String bookingReference;

  /** 사용자가 취소해 판매자 예약이 취소된 시각. */
  @Column(name = "cancelled_at")
  private Instant cancelledAt;

  /** 취소하며 판매자가 돌려준 금액. */
  @Column(name = "refunded_amount")
  private Long refundedAmount;

  /** 취소하지 못했거나 결과를 받아들일 수 없는 까닭. */
  @Column(name = "cancel_error", length = 32)
  private String cancelError;

  protected CheckoutItem() {}

  public CheckoutItem(
      Long checkoutId,
      int seq,
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      int quantity,
      long amount) {
    this.checkoutId = checkoutId;
    this.seq = seq;
    this.merchantId = merchantId;
    this.offerId = offerId;
    this.category = category;
    this.title = title;
    this.quantity = quantity;
    this.amount = amount;
  }

  /** 견적으로 확정한 항목. {@code searchedAmount}는 검색에서 본 금액이다. */
  public CheckoutItem(
      Long checkoutId,
      int seq,
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      long amount,
      long searchedAmount) {
    this(checkoutId, seq, merchantId, offerId, category, title, 1, amount);
    this.searchedAmount = searchedAmount;
  }

  /** 판매자 예약이 취소됐다. {@code errorCode}가 있으면 취소됐지만 환불을 사람이 확인해야 한다. */
  public void cancelled(long refundedAmount, @Nullable String errorCode, Instant now) {
    this.cancelledAt = now;
    this.refundedAmount = refundedAmount;
    this.cancelError = errorCode;
  }

  public void cancelFailed(String errorCode) {
    this.cancelError = errorCode;
  }

  public boolean isCancelled() {
    return cancelledAt != null;
  }

  public Instant getCancelledAt() {
    return cancelledAt;
  }

  public Long getRefundedAmount() {
    return refundedAmount;
  }

  public String getCancelError() {
    return cancelError;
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

  public String getMerchantId() {
    return merchantId;
  }

  public String getOfferId() {
    return offerId;
  }

  public OfferCategory getCategory() {
    return category;
  }

  public String getTitle() {
    return title;
  }

  public int getQuantity() {
    return quantity;
  }

  public long getAmount() {
    return amount;
  }

  public Long getSearchedAmount() {
    return searchedAmount;
  }

  public @Nullable String getBookingReference() {
    return bookingReference;
  }

  /** 예약이 확정됐다. */
  public void confirmed(@Nullable String bookingReference) {
    this.bookingReference = bookingReference;
  }
}
