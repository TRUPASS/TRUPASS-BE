package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.payment.event.PaymentStatusChangedEvent;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 결제사가 알려 온 결제 상태를 주문과 맞춘다. 완료된 주문의 결제가 우리 밖에서 취소됐으면 주문을 수동 확인으로 돌린다. 승인 · 실패는 주문 엔진이 결제를 부른 응답으로
 * 이미 다루므로 보지 않는다.
 */
@Component
class CheckoutPaymentListener {
  private static final Logger log = LoggerFactory.getLogger(CheckoutPaymentListener.class);

  private final CheckoutStore store;
  private final Clock clock;

  CheckoutPaymentListener(CheckoutStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  @EventListener
  void onPaymentStatusChanged(PaymentStatusChangedEvent event) {
    switch (event.status()) {
      case CANCELLED, PARTIALLY_CANCELLED ->
          store
              .paymentCancelledOutside(event.checkoutId(), event.paymentId(), clock.instant())
              .ifPresent(id ->
                  log.error(
                      "completed checkout payment was cancelled outside, needs manual review:"
                          + " checkout={} status={}",
                      id,
                      event.status()));
      case APPROVED, FAILED -> {}
    }
  }
}
