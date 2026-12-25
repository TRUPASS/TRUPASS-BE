package com.trupass.core.domain.autopayment.event;

/**
 * 결제를 시작하지 않고 끝났다(사용자가 멈춘 것은 뺀다). 끝내는 트랜잭션 안에서 발행한다. 결제를 시작한 뒤의 결과는 주문이 알린다.
 *
 * @param subject 주문 이름. 견적을 받기 전에 끝났으면 "AI 자동 결제"
 */
public record AutoPaymentNotPaidEvent(Long userId, Long searchId, String subject) {}
