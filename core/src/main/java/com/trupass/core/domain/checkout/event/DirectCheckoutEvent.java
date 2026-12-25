package com.trupass.core.domain.checkout.event;

/** 사용자가 직접 주문을 만들거나 승인하려 한다. 그 일을 하기 전에 발행한다. 자동 결제가 만들거나 승인할 때는 발행하지 않는다. */
public record DirectCheckoutEvent(Long userId) {}
