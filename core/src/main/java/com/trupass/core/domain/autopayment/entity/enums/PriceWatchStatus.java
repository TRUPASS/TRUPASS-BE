package com.trupass.core.domain.autopayment.entity.enums;

/** 조건부 자동 결제 예약의 상태. */
public enum PriceWatchStatus {
  /** 다음 회차를 기다린다. */
  WATCHING,
  /** 이번 회차를 검색하는 중이다. */
  SEARCHING,
  /** 목표가 이하의 조합을 찾아 자동 결제로 넘겼다. */
  BUYING,
  /** 예약이 확정됐다. */
  COMPLETED,
  /** 기한까지 목표가에 닿지 않았다. */
  EXPIRED,
  /** 사용자가 멈췄다. */
  CANCELLED,
  /** 더는 결제할 수 없거나, 결제 · 예약에 실패했다. 다시 결제하지 않는다. */
  FAILED;

  public boolean active() {
    return this == WATCHING || this == SEARCHING || this == BUYING;
  }
}
