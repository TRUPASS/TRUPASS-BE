package com.trupass.core.domain.checkout.service;

/**
 * 진행을 맡았던 실행자가 lease를 잃었다(잡은 시간이 지나 다른 실행자가 넘겨받았다). 이 실행자는 상태를 기록하거나 보상을 시작하지 않고 멈춘다. 넘겨받은 실행자가 주문을
 * 이어 간다.
 */
class LeaseLostException extends RuntimeException {
  LeaseLostException(Long checkoutId) {
    super("checkout lease lost: checkout=" + checkoutId);
  }
}
