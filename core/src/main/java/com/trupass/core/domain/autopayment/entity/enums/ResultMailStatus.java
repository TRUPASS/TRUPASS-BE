package com.trupass.core.domain.autopayment.entity.enums;

/** 결제하지 못했다고 알리는 메일의 상태. */
public enum ResultMailStatus {
  /** 보낼 차례를 기다린다. */
  PENDING,
  SENT,
  /** 끝내 보내지 못했다. */
  FAILED
}
