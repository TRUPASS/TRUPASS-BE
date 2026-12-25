package com.trupass.core.domain.autopayment.event;

/** 자동 결제를 켠 검색이 끝나 견적을 받을 차례다. 커밋된 뒤 받아 뒤에서 처리한다. */
public record AutoPaymentReadyEvent(Long autoPaymentId) {}
