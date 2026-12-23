package com.trupass.core.domain.ledger.entity;

import com.trupass.core.domain.ledger.entity.enums.LedgerAccount;
import com.trupass.core.domain.ledger.entity.enums.LedgerEntryType;
import com.trupass.core.global.common.Money;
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
import org.jspecify.annotations.Nullable;

/** 분개 한 줄. 넣기만 하고 고치지 않는다. 잘못 적었으면 반대 분개를 더한다. */
@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "entry_key", nullable = false, length = 200)
  private String entryKey;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Enumerated(EnumType.STRING)
  @Column(name = "entry_type", nullable = false, length = 24)
  private LedgerEntryType type;

  @Enumerated(EnumType.STRING)
  @Column(name = "debit_account", nullable = false, length = 24)
  private LedgerAccount debitAccount;

  @Enumerated(EnumType.STRING)
  @Column(name = "credit_account", nullable = false, length = 24)
  private LedgerAccount creditAccount;

  @Column(name = "merchant_id", nullable = false, length = 32)
  private String merchantId;

  @Column(nullable = false)
  private long amount;

  @Column(nullable = false, length = 3)
  private String currency;

  @Column(name = "external_id", length = 200)
  private @Nullable String externalId;

  @Column(name = "occurred_at", nullable = false)
  private Instant occurredAt;

  protected LedgerEntry() {}

  public LedgerEntry(
      String entryKey,
      Long checkoutId,
      LedgerEntryType type,
      String merchantId,
      Money amount,
      @Nullable String externalId,
      Instant occurredAt) {
    this.entryKey = entryKey;
    this.checkoutId = checkoutId;
    this.type = type;
    this.debitAccount = type.debit();
    this.creditAccount = type.credit();
    this.merchantId = merchantId;
    this.amount = amount.amount();
    this.currency = amount.currency();
    this.externalId = externalId;
    this.occurredAt = occurredAt;
  }

  /** 같은 돈의 움직임을 다시 적으려는 것인가(키는 이미 같다). */
  public boolean sameMovement(Long checkoutId, LedgerEntryType type, Money amount) {
    return this.checkoutId.equals(checkoutId)
        && this.type == type
        && this.amount == amount.amount()
        && this.currency.equals(amount.currency());
  }

  public Long getId() {
    return id;
  }

  public String getEntryKey() {
    return entryKey;
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public LedgerEntryType getType() {
    return type;
  }

  public LedgerAccount getDebitAccount() {
    return debitAccount;
  }

  public LedgerAccount getCreditAccount() {
    return creditAccount;
  }

  public String getMerchantId() {
    return merchantId;
  }

  public long getAmount() {
    return amount;
  }

  public String getCurrency() {
    return currency;
  }

  public @Nullable String getExternalId() {
    return externalId;
  }

  public Instant getOccurredAt() {
    return occurredAt;
  }
}
