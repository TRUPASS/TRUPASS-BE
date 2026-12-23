package com.trupass.core.domain.checkout.event;

/**
 * 사용자가 예약을 취소했고 환불까지 끝났다. 주문을 닫는 트랜잭션 안에서 동기로 발행한다. 받는 쪽은 {@link CheckoutCompletedEvent}처럼 할 일을 적어
 * 두기만 한다.
 */
public record CheckoutCancelledEvent(Long checkoutId, Long userId) {}
