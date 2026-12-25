package com.trupass.core.domain.payment.client;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import java.time.Instant;
import java.util.List;

/**
 * 사용자 → Trupass 결제(PG) 연동. service는 이 인터페이스만 안다.
 *
 * <p>구현체: {@code trupass.clients.payment=mock}(인프로세스 Mock PG, 타임아웃·실패 주입 가능) | {@code
 * toss}(토스페이먼츠). 연결은 {@code global/config/ClientConfig}에서만 한다.
 */
public interface PaymentClient {

  /**
   * 승인한 결제를 취소({@link #cancel})할 수 있는가. 주문 엔진은 실패하면 사용자 결제를 취소해 되돌리므로, 취소를 못 하는 결제사로는 주문을 시작하지
   * 않는다(되돌릴 수 없는 주문이 생긴다).
   */
  boolean supportsCancel();

  /** 결제사 이름(설정값 {@code trupass.clients.payment}와 같다). 주문에 적어 두고, 같은 결제사 설정일 때만 그 주문을 이어 간다. */
  String provider();

  /** 지난 결제를 {@link #transactions}와 {@link #totals}로 조회할 수 있는가. 못 하면 결제 대사를 하지 않는다. */
  boolean supportsRecords();

  /** {@code from}부터 {@code to} 전까지 있었던 거래(승인 · 취소)의 결제. 한 결제가 거래 수만큼 여러 번 나올 수 있다. */
  List<PaymentClientResDTO.Transaction> transactions(Instant from, Instant to);

  /** 결제 하나의 지금까지 합계. 없는 결제면 PAYMENT_NOT_FOUND로 실패한다. */
  PaymentClientResDTO.PaymentTotals totals(String paymentId);

  /** 사용자 결제를 승인한다(COLLECT). 주문당 1건이다. */
  PaymentClientResDTO.Approval approve(PaymentClientReqDTO.Approve request);

  /**
   * 등록된 결제 토큰(billing key)으로 사용자 확인 없이 결제한다(자동결제). 결제 권한 모드(AUTO_WITHIN_LIMIT,
   * PASSKEY_EVERY_PAYMENT)는 이 메서드를 부르기 전에 service가 확인한다. PG가 거절하면 PAYMENT_REJECTED, 응답이 늦으면
   * PG_TIMEOUT, PG 서버 오류면 PG_UNAVAILABLE로 실패한다.
   */
  PaymentClientResDTO.Approval approveWithBillingKey(
      PaymentClientReqDTO.ApproveWithBillingKey request);

  /** 결제를 전체 또는 부분 취소한다. 되돌리기에서는 이미 지급된 판매자 몫을 빼고 부분 취소한다. */
  PaymentClientResDTO.Cancellation cancel(PaymentClientReqDTO.Cancel request);

  /** PG 웹훅 서명을 검증하고 이벤트로 해석한다. 서명이 맞지 않으면 INVALID_WEBHOOK_SIGNATURE로 실패한다. */
  PaymentClientResDTO.WebhookEvent parseWebhook(PaymentClientReqDTO.Webhook webhook);

  /**
   * 카드 등록창(빌링 인증)이 돌려준 authKey로 결제 토큰(billing key)을 발급한다. authKey는 한 번만 쓸 수 있다. PG가 거절하면
   * BILLING_KEY_REJECTED, 응답이 늦으면 PG_TIMEOUT, PG 서버 오류면 PG_UNAVAILABLE로 실패한다.
   */
  PaymentClientResDTO.BillingKey issueBillingKey(PaymentClientReqDTO.IssueBillingKey request);

  /**
   * 결제 토큰을 폐기한다. 이미 폐기된 토큰이어도 성공으로 본다(여러 번 불러도 결과가 같다). 성공하면 부르는 쪽이 토큰을 지우므로, 폐기하지 못했으면 PG_TIMEOUT
   * · PG_UNAVAILABLE로 실패해야 한다.
   */
  void revokeBillingKey(PaymentClientReqDTO.RevokeBillingKey request);
}
