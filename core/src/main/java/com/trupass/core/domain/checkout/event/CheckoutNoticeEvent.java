package com.trupass.core.domain.checkout.event;

/**
 * 사용자에게 알릴 주문 결과가 정해졌다. 결과를 적는 트랜잭션 안에서 동기로 발행한다. 받는 쪽은 {@link CheckoutCompletedEvent}처럼 할 일을 적어
 * 두기만 한다.
 *
 * @param orderName 주문 이름(예: 도쿄 3박 4일)
 */
public record CheckoutNoticeEvent(Long checkoutId, Long userId, String orderName, Notice notice) {

  public enum Notice {
    /** 예약이 모두 확정됐다. */
    CONFIRMED,
    /** 예약하지 못했다. 결제했으면 모두 돌려줬다. */
    FAILED,
    /** 자동으로 끝내지 못해 운영자가 확인한다. */
    UNDER_REVIEW,
    /** 사용자가 취소했고 환불까지 끝났다. */
    CANCELLED,
    /** 판매자가 취소를 거절해 예약이 그대로다. */
    CANCELLATION_REJECTED
  }
}
