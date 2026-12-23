package com.trupass.core.domain.checkout.entity.enums;

/** 주문 전체 상태. 자동 되돌리기가 1회 재시도 후에도 실패하면 {@link #NEEDS_MANUAL_REVIEW}에서 멈춘다. */
public enum CheckoutStatus {
  /** 견적과 결제 권한 허락까지 끝나고 사용자 승인을 기다린다. 승인하면 {@link #IN_PROGRESS}. */
  DRAFT,
  IN_PROGRESS,
  COMPLETED,
  COMPENSATING,
  COMPENSATED,
  NEEDS_MANUAL_REVIEW,
  /** 완료된 주문을 사용자가 취소하는 중이다. 판매자 예약을 취소하고 환불한다. 끝나면 {@link #CANCELLED}. */
  CANCELLING,
  /** 사용자가 취소했고 환불까지 끝났다. */
  CANCELLED
}
