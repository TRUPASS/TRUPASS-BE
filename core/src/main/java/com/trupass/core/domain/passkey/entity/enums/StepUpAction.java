package com.trupass.core.domain.passkey.entity.enums;

/** 패스키 재확인(step-up)을 거쳐야 하는 민감 동작. 재확인 토큰은 여기 적힌 동작 하나(와 대상 하나)에만 쓸 수 있다. */
public enum StepUpAction {
  /** 회원 탈퇴 */
  USER_WITHDRAW(false),
  /** 결제수단 등록 */
  PAYMENT_METHOD_REGISTER(false),
  /** 결제수단 삭제. 대상은 결제수단 ID */
  PAYMENT_METHOD_DELETE(true),
  /** 패스키 추가 등록(두 번째부터) */
  PASSKEY_REGISTER(false),
  /** 패스키 삭제. 대상은 패스키 ID */
  PASSKEY_DELETE(true),
  /** 주문 승인(결제 권한의 승인 방식이 결제마다 패스키일 때). 대상은 주문 ID */
  CHECKOUT_APPROVE(true),
  /** 예약 취소. 대상은 주문 ID */
  BOOKING_CANCEL(true),
  /** 조건부 자동 결제 등록. 나중에 자동으로 결제되므로 조건을 정할 때 확인한다. 대상은 조건을 가져올 검색 ID */
  PRICE_WATCH_REGISTER(true);

  private final boolean hasTarget;

  StepUpAction(boolean hasTarget) {
    this.hasTarget = hasTarget;
  }

  /** 대상 ID(targetId)가 있어야 하는 동작인가. */
  public boolean hasTarget() {
    return hasTarget;
  }
}
