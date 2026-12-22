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
}
