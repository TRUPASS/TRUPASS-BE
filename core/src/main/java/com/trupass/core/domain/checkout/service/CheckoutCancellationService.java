package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 사용자가 완료된 예약을 취소한다. 항공과 숙소를 함께, 출발 전날(한국 날짜)까지 취소한다. 환불 금액은 판매자가 정하고, Trupass는 판매자가 돌려준 돈을 그대로
 * 돌려준다.
 *
 * <p>취소를 시작하는 것까지만 하고, 판매자 · 결제사 호출은 {@link CheckoutRunner}가 뒤에서 한다. 이 클래스는 트랜잭션을 열지 않는다.
 */
@Service
public class CheckoutCancellationService {
  private static final Logger log = LoggerFactory.getLogger(CheckoutCancellationService.class);

  private final CheckoutStore store;
  private final CheckoutRunner runner;
  private final MerchantClient merchantClient;
  private final PaymentChargeService paymentChargeService;
  private final StepUpService stepUpService;
  private final Clock clock;

  public CheckoutCancellationService(
      CheckoutStore store,
      CheckoutRunner runner,
      MerchantClient merchantClient,
      PaymentChargeService paymentChargeService,
      StepUpService stepUpService,
      Clock clock) {
    this.store = store;
    this.runner = runner;
    this.merchantClient = merchantClient;
    this.paymentChargeService = paymentChargeService;
    this.stepUpService = stepUpService;
    this.clock = clock;
  }

  /**
   * 지금 취소하면 돌려받을 금액. 아무것도 바꾸지 않는다.
   *
   * @throws GeneralException 내 주문이 아니면 {@code CHECKOUT404_1}, 완료된 주문이 아니면 {@code CHECKOUT409_1},
   *     출발일이 됐으면 {@code CHECKOUT409_7}, 결제한 결제사가 지금 설정과 다르면 {@code CHECKOUT503_2}, 판매자 오류는 {@code
   *     MERCHANT*}
   */
  public CheckoutResDTO.CheckoutCancellationQuote quote(Long userId, Long checkoutId) {
    CheckoutStore.Snapshot snapshot = store.loadCancellable(userId, checkoutId, clock.instant());
    Checkout checkout = snapshot.checkout();
    if (!paymentChargeService.supportsCancel()
        || !checkout.getPaymentProvider().equals(paymentChargeService.provider())) {
      throw new GeneralException(CheckoutErrorCode.REFUND_UNAVAILABLE);
    }
    List<CheckoutResDTO.CheckoutCancellationItem> items = new ArrayList<>();
    long refund = 0;
    for (CheckoutItem item : snapshot.items()) {
      Money itemRefund =
          merchantClient
              .quoteCancellation(
                  item.getMerchantId(),
                  snapshot.step(CheckoutStepType.CONFIRM, item.getId()).getExternalId())
              .refundAmount();
      if (!itemRefund.currency().equals(checkout.getCurrency())) {
        // 돌려받을 금액을 주문 통화로 말할 수 없다.
        throw new GeneralException(MerchantErrorCode.REJECTED);
      }
      refund += itemRefund.amount();
      items.add(
          new CheckoutResDTO.CheckoutCancellationItem(
              item.getCategory(),
              item.getTitle(),
              item.getAmount(),
              itemRefund.amount(),
              item.getAmount() - itemRefund.amount()));
    }
    return new CheckoutResDTO.CheckoutCancellationQuote(
        checkoutId,
        checkout.getTotalAmount(),
        refund,
        checkout.getTotalAmount() - refund,
        checkout.getCurrency(),
        items);
  }

  /**
   * 취소를 시작한다. 바로 돌려주는 상태는 {@code CANCELLING}이다.
   *
   * @param agreedRefund 사용자가 화면에서 확인한 환불 금액. 지금 돌려받을 금액이 이보다 적으면 취소하지 않는다
   * @param stepUpToken {@code X-Step-Up-Token} 헤더 값(동작 {@code BOOKING_CANCEL}, 대상 주문 ID)
   * @throws GeneralException {@link #quote}와 같고, 환불 금액이 줄었으면 {@code CHECKOUT409_8}, 재확인 문제는 {@code
   *     PASSKEY*}
   */
  public CheckoutResDTO.CheckoutProgress cancel(
      Long userId, Long checkoutId, long agreedRefund, @Nullable String stepUpToken) {
    // 재확인 토큰을 쓰기 전에 취소할 수 있는지와 금액을 본다.
    if (quote(userId, checkoutId).refundAmount() < agreedRefund) {
      throw new GeneralException(CheckoutErrorCode.REFUND_CHANGED);
    }
    stepUpService.require(
        userId, StepUpAction.BOOKING_CANCEL, String.valueOf(checkoutId), stepUpToken);
    Instant now = clock.instant();
    CheckoutStore.Snapshot started = store.startCancellation(userId, checkoutId, agreedRefund, now);
    runner.runInBackground(checkoutId);
    log.info("cancellation started: checkout={} agreedRefund={}", checkoutId, agreedRefund);
    return CheckoutService.progress(started);
  }
}
