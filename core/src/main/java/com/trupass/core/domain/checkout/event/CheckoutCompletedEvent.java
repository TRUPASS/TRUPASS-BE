package com.trupass.core.domain.checkout.event;

/**
 * 주문이 완료됐다(판매자 예약이 모두 확정되고 정산도 맞다). 주문을 닫는 트랜잭션 안에서 동기로 발행한다. 받는 쪽은 할 일을 같은 트랜잭션에 적어 두기만 하고, 외부 호출은
 * 트랜잭션이 끝난 뒤에 한다.
 */
public record CheckoutCompletedEvent(Long checkoutId, Long userId) {}
