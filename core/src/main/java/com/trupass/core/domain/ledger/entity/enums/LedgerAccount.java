package com.trupass.core.domain.ledger.entity.enums;

/** 원장 계정. */
public enum LedgerAccount {
  /** 결제사(PG)에서 받을 돈. 자산이라 차변이 늘어난 것이다. */
  PG_RECEIVABLE,
  /** 사용자에게서 맡아 판매자에게 줄 돈. 부채라 대변이 늘어난 것이다. 주문이 끝나면 0이어야 한다. */
  CUSTOMER_DEPOSIT,
  /** 판매자에게 지급하는 데 쓰는 잔액. 자산이라 대변이 줄어든 것이다. */
  MERCHANT_BALANCE
}
