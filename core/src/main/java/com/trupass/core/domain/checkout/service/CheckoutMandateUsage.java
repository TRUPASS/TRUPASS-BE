package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.mandate.service.MandateUsage;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** 결제 권한 화면의 이번 달 사용액. 승인할 때 월 한도를 검사하는 값({@link CheckoutStore#usedThisMonth})을 그대로 준다. */
@Component
class CheckoutMandateUsage implements MandateUsage {
  private final CheckoutStore store;

  CheckoutMandateUsage(CheckoutStore store) {
    this.store = store;
  }

  @Override
  public long usedThisMonth(Long userId, Instant now) {
    return store.usedThisMonth(userId, now);
  }
}
