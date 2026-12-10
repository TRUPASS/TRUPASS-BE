package com.trupass.core.domain.payment.entity;

import com.trupass.core.domain.payment.entity.enums.CardType;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.global.common.crypto.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 등록한 카드. 카드 번호 전체는 갖지 않고, PG가 발급한 결제 토큰(billing key)과 화면에 보여 줄 정보만 둔다. billing key는 DB에 암호화해서 넣고
 * 응답에는 넣지 않는다.
 */
@Entity
@Table(name = "payment_methods")
public class PaymentMethod {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Convert(converter = EncryptedStringConverter.class)
  @Column(name = "billing_key", nullable = false, length = 512)
  private String billingKey;

  @Column(name = "card_company", nullable = false, length = 64)
  private String cardCompany;

  @Enumerated(EnumType.STRING)
  @Column(name = "card_type", nullable = false, length = 16)
  private CardType cardType;

  @Column(name = "card_last4", nullable = false, length = 4)
  private String cardLast4;

  @Column(name = "expiry_month")
  private Integer expiryMonth;

  @Column(name = "expiry_year")
  private Integer expiryYear;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private PaymentMethodStatus status;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "deleted_at")
  private Instant deletedAt;

  /** 이 카드가 묶인 결제 권한. 없으면 null. */
  @Column(name = "mandate_id")
  private Long mandateId;

  /** 묶인 결제 권한의 유효기간 마지막 날(한국 날짜). 이 날이 지나면 연결이 풀린 것으로 본다. */
  @Column(name = "mandate_valid_until")
  private LocalDate mandateValidUntil;

  protected PaymentMethod() {}

  public PaymentMethod(
      Long userId,
      String billingKey,
      String cardCompany,
      CardType cardType,
      String cardLast4,
      Integer expiryMonth,
      Integer expiryYear,
      Instant now) {
    this.userId = userId;
    this.billingKey = billingKey;
    this.cardCompany = cardCompany;
    this.cardType = cardType;
    this.cardLast4 = cardLast4;
    this.expiryMonth = expiryMonth;
    this.expiryYear = expiryYear;
    this.status = PaymentMethodStatus.ACTIVE;
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 삭제한다. 행은 지우지 않고 DELETED로 바꾼다(결제·서명 기록이 가리킬 수 있다). 이미 삭제했으면 그대로 둔다. */
  public void delete(Instant now) {
    if (status == PaymentMethodStatus.DELETED) {
      return;
    }
    this.status = PaymentMethodStatus.DELETED;
    this.deletedAt = now;
    this.updatedAt = now;
  }

  /** 결제 권한에 묶는다. 이미 다른 권한에 묶여 있으면 새 권한으로 바꾼다. */
  public void linkMandate(Long mandateId, LocalDate validUntil, Instant now) {
    this.mandateId = mandateId;
    this.mandateValidUntil = validUntil;
    this.updatedAt = now;
  }

  /** 그 결제 권한과의 연결을 푼다. 다른 권한에 묶여 있으면 그대로 둔다. */
  public void unlinkMandate(Long mandateId, Instant now) {
    if (this.mandateId == null || !this.mandateId.equals(mandateId)) {
      return;
    }
    this.mandateId = null;
    this.mandateValidUntil = null;
    this.updatedAt = now;
  }

  /**
   * 그 날짜에 유효한 결제 권한에 묶여 있는지. 유효기간 마지막 날까지는 묶여 있다.
   *
   * @param today 한국 날짜
   */
  public boolean isLinkedToMandate(LocalDate today) {
    return mandateId != null && !today.isAfter(mandateValidUntil);
  }

  /** PG에 넘길 결제 토큰(복호화한 값). PG 호출에만 쓰고 응답·로그에 넣지 않는다. */
  public String billingKeyForPg() {
    return billingKey;
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public String getCardCompany() {
    return cardCompany;
  }

  public CardType getCardType() {
    return cardType;
  }

  public String getCardLast4() {
    return cardLast4;
  }

  public Integer getExpiryMonth() {
    return expiryMonth;
  }

  public Integer getExpiryYear() {
    return expiryYear;
  }

  public PaymentMethodStatus getStatus() {
    return status;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getDeletedAt() {
    return deletedAt;
  }

  public Long getMandateId() {
    return mandateId;
  }

  public LocalDate getMandateValidUntil() {
    return mandateValidUntil;
  }
}
