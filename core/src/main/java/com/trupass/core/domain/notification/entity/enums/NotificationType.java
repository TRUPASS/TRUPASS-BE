package com.trupass.core.domain.notification.entity.enums;

/** 알림 종류. 화면이 이것으로 문장과 이동할 곳을 정한다. */
public enum NotificationType {
  /** 예약이 확정됐다. */
  BOOKING_CONFIRMED,
  /** 예약하지 못했다. 결제했으면 모두 돌려줬다. */
  BOOKING_FAILED,
  /** 자동으로 끝내지 못해 운영자가 확인하고 있다. */
  BOOKING_UNDER_REVIEW,
  /** 예약을 취소했고 환불까지 끝났다. */
  BOOKING_CANCELLED,
  /** 판매자가 취소를 거절해 예약이 그대로다. */
  CANCELLATION_REJECTED,
  /** AI 자동 결제를 하지 않았다(결제를 시작하기 전에 끝났다). */
  AUTO_PAYMENT_NOT_PAID,
  /** 조건부 자동 결제가 끝났다(기한까지 목표가에 닿지 않았거나, 기다려도 결제할 수 없게 됐다). */
  PRICE_WATCH_ENDED,
  /** 여행이 일주일 안으로 다가왔다. */
  DEPARTURE_SOON,
  /** 내일 떠난다. */
  DEPARTURE_TOMORROW,
  /** 패스키 초기화를 요청했다. 본인이 아니면 취소해야 한다. */
  PASSKEY_RESET_REQUESTED,
  /** 패스키를 초기화했다. */
  PASSKEY_RESET_COMPLETED
}
