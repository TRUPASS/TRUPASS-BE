package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.payment.service.PaymentMethodUsage;
import org.springframework.stereotype.Component;

/** 예약하거나 되돌리는 중인 주문은 카드를 쓴다(결제, 결제됐는지 다시 확인). 완료한 주문의 취소 · 환불은 결제 키로 하므로 카드가 없어도 된다. */
@Component
class CheckoutPaymentMethodUsage implements PaymentMethodUsage {
  private final CheckoutRepository checkoutRepository;

  CheckoutPaymentMethodUsage(CheckoutRepository checkoutRepository) {
    this.checkoutRepository = checkoutRepository;
  }

  @Override
  public boolean isInUse(Long paymentMethodId) {
    return checkoutRepository.existsByPaymentMethodIdAndStatusIn(
        paymentMethodId, CheckoutStore.BOOKING);
  }
}
