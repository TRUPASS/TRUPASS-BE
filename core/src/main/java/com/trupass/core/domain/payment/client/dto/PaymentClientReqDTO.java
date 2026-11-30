package com.trupass.core.domain.payment.client.dto;

import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.util.List;
import java.util.Map;

/** {@code PaymentClient}에 넘기는 요청 형식. */
public final class PaymentClientReqDTO {
  private PaymentClientReqDTO() {}

  /**
   * 사용자 → Trupass 결제 승인(COLLECT). 주문당 1건이다.
   *
   * @param paymentToken FE 결제창이 돌려준 PG 측 인증 토큰(토스의 paymentKey 등).
   */
  public record Approve(
      String checkoutId, Money amount, String paymentToken, IdempotencyKey idempotencyKey) {}

  /**
   * 결제 취소.
   *
   * @param cancelAmount null이면 전체 취소, 값이 있으면 그 금액만큼 부분 취소.
   */
  public record Cancel(
      String paymentId, Money cancelAmount, String reason, IdempotencyKey idempotencyKey) {

    public boolean isPartial() {
      return cancelAmount != null;
    }
  }

  /** PG 웹훅 원문. 서명 검증은 client가 하므로 본문 바이트를 손대지 않고 그대로 넘긴다. */
  public record Webhook(Map<String, List<String>> headers, byte[] body) {
    public Webhook {
      headers = Map.copyOf(headers);
      body = body.clone();
    }

    @Override
    public byte[] body() {
      return body.clone();
    }
  }

  /**
   * 결제 토큰(billing key) 발급.
   *
   * @param authKey 카드 등록창이 성공 주소로 돌려준 인증 키. 한 번만 쓸 수 있다.
   * @param customerKey 카드 등록창을 열 때 쓴 고객 키. 발급된 billing key는 이 고객에 묶인다.
   */
  public record IssueBillingKey(String authKey, String customerKey) {}

  /**
   * 결제 토큰으로 자동결제.
   *
   * @param checkoutId PG 주문 번호로 쓴다(토스 orderId: 6~64자, 영문·숫자·{@code -_=}).
   * @param orderName 카드 명세서·결제 내역에 보이는 주문 이름.
   * @param idempotencyKey 같은 키로 다시 보내면 PG가 결제를 두 번 하지 않는다.
   */
  public record ApproveWithBillingKey(
      String billingKey,
      String customerKey,
      String checkoutId,
      String orderName,
      Money amount,
      IdempotencyKey idempotencyKey) {}

  /** 결제 토큰 폐기. 토스는 billing key와 고객 키를 함께 확인한다. */
  public record RevokeBillingKey(String billingKey, String customerKey) {}
}
