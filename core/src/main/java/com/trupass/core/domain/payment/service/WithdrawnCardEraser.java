package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.service.WithdrawnCardStore.Claim;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 탈퇴한 회원의 카드를 지운다. PG에서 결제 토큰을 폐기한 뒤 카드 정보와 토큰을 비운다. {@code
 * trupass.payment.withdrawn-card-erase-interval}(기본 1분)마다 지울 카드를 찾는다.
 *
 * <p>PG가 실패하면 간격을 늘려 가며 성공할 때까지 다시 한다. 토큰을 폐기한 뒤 비우기 전에 서버가 꺼져도 다시 폐기하면 된다(폐기는 여러 번 불러도 결과가 같다).
 */
@Component
class WithdrawnCardEraser {
  private static final Logger log = LoggerFactory.getLogger(WithdrawnCardEraser.class);

  private final WithdrawnCardStore store;
  private final PaymentClient paymentClient;
  private final List<PaymentMethodUsage> usages;
  private final AtomicBoolean erasing = new AtomicBoolean();

  WithdrawnCardEraser(
      WithdrawnCardStore store, PaymentClient paymentClient, List<PaymentMethodUsage> usages) {
    this.store = store;
    this.paymentClient = paymentClient;
    this.usages = usages;
  }

  /** {@code fixedDelay}를 쓰지 않는 까닭은 {@code DocumentMailSender}와 같다. 앞 실행이 남아 있으면 건너뛴다. */
  @Scheduled(
      fixedRateString = "${trupass.payment.withdrawn-card-erase-interval:1m}",
      initialDelayString = "${trupass.payment.withdrawn-card-erase-interval:1m}")
  void eraseDue() {
    if (!erasing.compareAndSet(false, true)) {
      return;
    }
    try {
      for (Long paymentMethodId : store.due()) {
        try {
          erase(paymentMethodId);
        } catch (RuntimeException e) {
          // 한 장이 잘못돼도 나머지는 지운다.
          log.error("withdrawn card could not be handled: paymentMethod={}", paymentMethodId, e);
        }
      }
    } finally {
      erasing.set(false);
    }
  }

  private void erase(Long paymentMethodId) {
    // 탈퇴하면 결제 권한이 닫혀 새 주문을 시작할 수 없다. 여기서 쓰지 않는 카드는 뒤에도 쓰이지 않는다.
    if (usages.stream().anyMatch(usage -> usage.isInUse(paymentMethodId))) {
      store.waitForUse(paymentMethodId);
      return;
    }
    Claim claim = store.claim(paymentMethodId).orElse(null);
    if (claim == null) {
      return;
    }
    if (claim.revoke() != null) {
      try {
        paymentClient.revokeBillingKey(claim.revoke());
      } catch (RuntimeException e) {
        // 예외를 통째로 남기지 않는다. 연결 오류의 메시지에 결제 토큰이 든 주소가 들어갈 수 있다.
        String error =
            e instanceof GeneralException known
                ? known.getErrorCode().getCode()
                : e.getClass().getSimpleName();
        if (store.retryLater(claim)) {
          log.error(
              "withdrawn card token still not revoked: paymentMethod={} attempt={} error={}",
              paymentMethodId,
              claim.attempt(),
              error);
        } else {
          log.warn(
              "withdrawn card token not revoked, will retry: paymentMethod={} attempt={} error={}",
              paymentMethodId,
              claim.attempt(),
              error);
        }
        return;
      }
    }
    store.erased(claim);
    log.info("withdrawn card erased: paymentMethod={}", paymentMethodId);
  }
}
