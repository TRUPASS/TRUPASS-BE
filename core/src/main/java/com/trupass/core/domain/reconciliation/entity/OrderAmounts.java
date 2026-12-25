package com.trupass.core.domain.reconciliation.entity;

import java.util.SortedSet;

/**
 * 한 주문에서 지금까지 사용자가 낸 돈과 돌려받은 돈을 결제사와 원장에서 각각 읽은 값(원).
 *
 * @param paymentIds 이 주문의 결제 키들. 원장에 적힌 것과 결제사 거래 내역에서 본 것을 합쳤다
 */
public record OrderAmounts(
    SortedSet<String> paymentIds,
    long pgPaid,
    long pgRefunded,
    long ledgerPaid,
    long ledgerRefunded) {

  public boolean matches() {
    return pgPaid == ledgerPaid && pgRefunded == ledgerRefunded;
  }
}
