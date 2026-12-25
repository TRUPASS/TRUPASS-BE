package com.trupass.core.domain.payment.service;

/** 그 결제수단을 아직 쓰고 있는지 답한다. 탈퇴한 회원의 카드를 지우기 전에 묻는다. 쓰는 쪽(주문)이 구현한다. 그래야 결제가 주문을 의존하지 않는다. */
public interface PaymentMethodUsage {

  /** 앞으로 이 결제수단의 결제 토큰으로 결제사를 부를 수 있는가. */
  boolean isInUse(Long paymentMethodId);
}
