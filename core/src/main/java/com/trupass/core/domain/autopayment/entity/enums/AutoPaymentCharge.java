package com.trupass.core.domain.autopayment.entity.enums;

/** 자동 결제에서 돈이 어떻게 됐는지. */
public enum AutoPaymentCharge {
  /** 빠지지 않았다. */
  NONE,
  /** 결제하는 중이다. */
  PENDING,
  /** 결제했다. */
  PAID,
  /** 결제했다가 모두 돌려줬다. */
  REFUNDED,
  /** 자동으로 끝내지 못해 운영자가 확인하고 있다. */
  UNDER_REVIEW
}
