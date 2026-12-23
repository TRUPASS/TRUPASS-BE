package com.trupass.core.domain.ledger.entity.enums;

/** 돈의 움직임과 그 분개(차변 → 대변). */
public enum LedgerEntryType {
  /** 사용자 → Trupass 결제(COLLECT) */
  CUSTOMER_PAYMENT(LedgerAccount.PG_RECEIVABLE, LedgerAccount.CUSTOMER_DEPOSIT),
  /** Trupass → 사용자 환불(결제 취소) */
  CUSTOMER_REFUND(LedgerAccount.CUSTOMER_DEPOSIT, LedgerAccount.PG_RECEIVABLE),
  /** Trupass → 판매자 지급(PAY) */
  MERCHANT_PAYMENT(LedgerAccount.CUSTOMER_DEPOSIT, LedgerAccount.MERCHANT_BALANCE),
  /** 판매자 → Trupass 환불(예약 취소) */
  MERCHANT_REFUND(LedgerAccount.MERCHANT_BALANCE, LedgerAccount.CUSTOMER_DEPOSIT);

  private final LedgerAccount debit;
  private final LedgerAccount credit;

  LedgerEntryType(LedgerAccount debit, LedgerAccount credit) {
    this.debit = debit;
    this.credit = credit;
  }

  public LedgerAccount debit() {
    return debit;
  }

  public LedgerAccount credit() {
    return credit;
  }
}
