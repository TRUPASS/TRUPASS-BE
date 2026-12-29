package com.trupass.core.domain.autopayment.entity.enums;

/** 자동 결제 한 건의 상태. */
public enum AutoPaymentStatus {
  /** 검색하거나, 견적과 조건을 확인하거나, 안내 메일을 보내는 중이다. 아직 시간을 세지 않는다. */
  PREPARING,
  /** 안내 메일을 보냈고 결제할 때까지 세는 중이다. */
  SCHEDULED,
  /** 결제와 예약을 진행하는 중이다. 이때부터는 멈출 수 없다. */
  PAYING,
  /** 예약이 확정됐다. */
  COMPLETED,
  /** 조건이 맞지 않아 결제하지 않았다. */
  SKIPPED,
  /** 사용자가 멈췄다. */
  CANCELLED,
  /** 결제 직전 확인, 결제, 예약 가운데 하나가 실패했다. 다시 결제하지 않는다. */
  FAILED;

  /** 아직 결제를 시작하지 않아 멈출 수 있는가. */
  public boolean waiting() {
    return this == PREPARING || this == SCHEDULED;
  }
}
