package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.entity.PaymentCustomer;
import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.repository.PaymentCustomerRepository;
import com.trupass.core.domain.payment.repository.PaymentMethodRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * 주문 진행(checkout)이 쓰는 사용자 결제 창구. 등록한 결제수단의 결제 토큰(billing key)으로 결제하고, 결제를 전체 · 부분 취소한다. 다른 도메인이
 * 결제수단 리포지토리나 PG client를 직접 쓰지 않게 한다(규칙 4).
 *
 * <p>트랜잭션을 열지 않는다. 결제수단은 리포지토리 조회 한 번으로 읽고, PG 호출은 그 밖에서 한다(규칙 6). 같은 멱등키로 다시 부르면 PG가 처음 결과를 돌려준다.
 */
@Service
public class PaymentChargeService {
  private final PaymentMethodRepository paymentMethodRepository;
  private final PaymentCustomerRepository paymentCustomerRepository;
  private final PaymentClient paymentClient;

  public PaymentChargeService(
      PaymentMethodRepository paymentMethodRepository,
      PaymentCustomerRepository paymentCustomerRepository,
      PaymentClient paymentClient) {
    this.paymentMethodRepository = paymentMethodRepository;
    this.paymentCustomerRepository = paymentCustomerRepository;
    this.paymentClient = paymentClient;
  }

  /** 설정된 결제사가 결제 취소를 지원하는가({@link PaymentClient#supportsCancel}). */
  public boolean supportsCancel() {
    return paymentClient.supportsCancel();
  }

  /** 설정된 결제사 이름({@link PaymentClient#provider}). */
  public String provider() {
    return paymentClient.provider();
  }

  /** 승인된 결제. */
  public record Charged(String paymentId, Money amount, Instant approvedAt) {}

  /** 취소 결과. {@code remaining}은 아직 취소하지 않은 금액이다. */
  public record Cancelled(
      String paymentId, Money cancelled, Money remaining, Instant cancelledAt) {}

  /** 내 ACTIVE 결제수단인지 미리 본다(주문을 만들기 전에). 아니면 {@code PAYMENT404_2}. */
  public void requireUsable(Long userId, Long paymentMethodId) {
    paymentMethodRepository
        .findByIdAndUserIdAndStatus(paymentMethodId, userId, PaymentMethodStatus.ACTIVE)
        .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
  }

  /**
   * 내 ACTIVE 결제수단으로 결제한다.
   *
   * @throws GeneralException 결제수단이 없거나 남의 것이면 {@code PAYMENT404_2}, PG가 거절하면 {@code PAYMENT422_1},
   *     시간 초과면 {@code PAYMENT504_1}, PG 오류면 {@code PAYMENT502_1}.
   */
  public Charged charge(
      Long userId,
      Long paymentMethodId,
      String checkoutId,
      String orderName,
      Money amount,
      IdempotencyKey idempotencyKey) {
    PaymentMethod method =
        paymentMethodRepository
            .findByIdAndUserIdAndStatus(paymentMethodId, userId, PaymentMethodStatus.ACTIVE)
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    String customerKey =
        paymentCustomerRepository
            .findById(userId)
            .map(PaymentCustomer::getCustomerKey)
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    PaymentClientResDTO.Approval approval =
        paymentClient.approveWithBillingKey(
            new PaymentClientReqDTO.ApproveWithBillingKey(
                method.billingKeyForPg(),
                customerKey,
                checkoutId,
                orderName,
                amount,
                idempotencyKey));
    return new Charged(approval.paymentId(), approval.amount(), approval.approvedAt());
  }

  /**
   * 결제를 취소한다. {@code amount}가 null이면 남은 금액 전체다.
   *
   * @throws GeneralException 남은 금액보다 많으면 {@code PAYMENT422_2}, 시간 초과면 {@code PAYMENT504_1}, PG 오류면
   *     {@code PAYMENT502_1}.
   */
  public Cancelled cancel(
      String paymentId, Money amount, String reason, IdempotencyKey idempotencyKey) {
    PaymentClientResDTO.Cancellation cancellation =
        paymentClient.cancel(
            new PaymentClientReqDTO.Cancel(paymentId, amount, reason, idempotencyKey));
    return new Cancelled(
        cancellation.paymentId(),
        cancellation.cancelledAmount(),
        cancellation.remainingAmount(),
        cancellation.cancelledAt());
  }
}
