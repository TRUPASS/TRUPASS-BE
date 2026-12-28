package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutService;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 예정 시각이 된 자동 결제를 주기({@code trupass.auto-payment.check-interval}, 기본 5초)마다 결제한다.
 *
 * <p>주문을 승인하는 트랜잭션 안에서 {@code SCHEDULED → PAYING}도 함께 적는다. 둘 다 남거나 둘 다 남지 않으므로, 서버가 어디서 꺼져도 한 번만
 * 승인한다. 승인한 주문은 주문 엔진이 같은 멱등키로 이어 간다({@code CheckoutResumer}).
 *
 * <p>막히면 까닭을 남기고 끝낸다. 다시 결제하지 않는다.
 */
@Component
class AutoPaymentPayer {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentPayer.class);

  private static final Map<BaseErrorCode, AutoPaymentReason> REASONS =
      Map.of(
          CheckoutErrorCode.QUOTE_EXPIRED, AutoPaymentReason.QUOTE_EXPIRED,
          CheckoutErrorCode.ALREADY_RUNNING, AutoPaymentReason.OTHER_PAYMENT_RUNNING,
          CheckoutErrorCode.MANDATE_CHANGED, AutoPaymentReason.MANDATE_UNAVAILABLE,
          MandateErrorCode.NO_USABLE_MANDATE, AutoPaymentReason.MANDATE_UNAVAILABLE,
          MandateErrorCode.AUTO_PAYMENT_NOT_ALLOWED, AutoPaymentReason.MANDATE_UNAVAILABLE,
          MandateErrorCode.CATEGORY_NOT_ALLOWED, AutoPaymentReason.MANDATE_UNAVAILABLE,
          MandateErrorCode.PER_PAYMENT_LIMIT_EXCEEDED, AutoPaymentReason.OVER_PAYMENT_LIMIT,
          MandateErrorCode.MONTHLY_LIMIT_EXCEEDED, AutoPaymentReason.OVER_MONTHLY_LIMIT,
          PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND, AutoPaymentReason.CARD_UNAVAILABLE);

  /** 승인 트랜잭션을 되돌리고 이 까닭으로 끝낸다. */
  private static final class NotPayableException extends RuntimeException {
    private final AutoPaymentReason reason;

    NotPayableException(AutoPaymentReason reason) {
      super(reason.name(), null, false, false);
      this.reason = reason;
    }
  }

  private final AutoPaymentStore store;
  private final AutoPaymentPolicy policy;
  private final CheckoutService checkoutService;
  private final CheckoutTripService checkoutTripService;
  private final Clock clock;
  private final AtomicBoolean running = new AtomicBoolean();

  AutoPaymentPayer(
      AutoPaymentStore store,
      AutoPaymentPolicy policy,
      CheckoutService checkoutService,
      CheckoutTripService checkoutTripService,
      Clock clock) {
    this.store = store;
    this.policy = policy;
    this.checkoutService = checkoutService;
    this.checkoutTripService = checkoutTripService;
    this.clock = clock;
  }

  @Scheduled(
      initialDelayString = "${trupass.auto-payment.check-interval:5s}",
      fixedRateString = "${trupass.auto-payment.check-interval:5s}")
  void payDue() {
    // 가상 스레드 스케줄러는 앞 실행이 끝나지 않아도 다음을 시작한다.
    if (!running.compareAndSet(false, true)) {
      return;
    }
    try {
      for (AutoPayment payment : store.due()) {
        try {
          pay(payment);
        } catch (RuntimeException e) {
          // 끝냈다고 적지도 못했다(DB 오류 등). 결제를 시작하지 않았으므로 다음 차례에 처음부터 다시 본다.
          log.error("auto payment {} not handled", payment.getId(), e);
        }
      }
    } finally {
      running.set(false);
    }
  }

  void pay(AutoPayment payment) {
    Long id = payment.getId();
    if (!policy.openFor(payment.getUserId())) {
      store.skip(id, AutoPaymentReason.FEATURE_OFF);
      return;
    }
    Long checkoutId = payment.getCheckoutId();
    if (checkoutId == null) {
      // 하루가 지나 주문 초안을 지웠다. 서버가 오래 꺼져 있었다.
      store.notPaid(id, AutoPaymentReason.QUOTE_EXPIRED);
      return;
    }
    AutoPaymentReason reason;
    try {
      checkoutService.approveAuto(
          payment.getUserId(), checkoutId, () -> start(payment, checkoutId));
      log.info("auto payment {} started: checkout={}", id, checkoutId);
      return;
    } catch (NotPayableException e) {
      reason = e.reason;
    } catch (GeneralException e) {
      log.info("auto payment {} not started: {}", id, e.getErrorCode().getCode());
      reason = REASONS.getOrDefault(e.getErrorCode(), AutoPaymentReason.PAYMENT_FAILED);
    } catch (RuntimeException e) {
      log.error("auto payment {} failed unexpectedly", id, e);
      reason = AutoPaymentReason.PAYMENT_FAILED;
    }
    // 그사이 멈췄거나 다른 서버가 결제를 시작했으면 아무것도 하지 않는다.
    store.notPaid(id, reason);
  }

  /** 주문을 잠근 승인 트랜잭션 안에서 부른다. */
  private void start(AutoPayment payment, Long checkoutId) {
    if (checkoutTripService.overlapsBooked(payment.getUserId(), checkoutId)) {
      throw new NotPayableException(AutoPaymentReason.DATE_CONFLICT);
    }
    // 예정 시각은 낮이었어도 서버가 꺼져 있다가 밤에 다시 떴을 수 있다.
    if (store.nightBlocked(payment, clock.instant())) {
      throw new NotPayableException(AutoPaymentReason.NIGHT_NOT_AGREED);
    }
    if (!store.startPaying(payment.getId())) {
      // 그사이 사용자가 멈췄다. 승인을 되돌린다. 이미 끝났으므로 이 까닭은 남지 않는다.
      throw new NotPayableException(AutoPaymentReason.PAYMENT_FAILED);
    }
  }
}
