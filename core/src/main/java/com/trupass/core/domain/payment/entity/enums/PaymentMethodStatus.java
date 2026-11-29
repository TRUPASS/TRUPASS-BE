package com.trupass.core.domain.payment.entity.enums;

/** 결제수단 상태. 삭제한 카드는 행을 지우지 않고 DELETED로 둔다(결제·서명 기록이 가리킬 수 있다). */
public enum PaymentMethodStatus {
  ACTIVE,
  DELETED
}
