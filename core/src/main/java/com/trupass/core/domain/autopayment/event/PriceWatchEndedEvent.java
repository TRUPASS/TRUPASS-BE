package com.trupass.core.domain.autopayment.event;

/**
 * 조건부 자동 결제가 자동 결제로 넘어가지 못하고 끝났다(사용자가 멈춘 것은 뺀다). 끝내는 트랜잭션 안에서 발행한다. 넘긴 뒤의 결과는 자동 결제가 알린다.
 *
 * @param searchId 조건을 가져온 검색
 */
public record PriceWatchEndedEvent(Long userId, Long searchId, String subject) {}
