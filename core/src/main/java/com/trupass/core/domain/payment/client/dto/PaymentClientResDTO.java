package com.trupass.core.domain.payment.client.dto;

import com.trupass.core.global.common.Money;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** {@code PaymentClient}가 돌려주는 응답 형식. */
public final class PaymentClientResDTO {
  private PaymentClientResDTO() {}

  /**
   * @param paymentId PG가 발급한 결제 식별자(토스의 paymentKey 등).
   */
  public record Approval(String paymentId, String checkoutId, Money amount, Instant approvedAt) {}

  public record Cancellation(
      String paymentId, Money cancelledAmount, Money remainingAmount, Instant cancelledAt) {}

  /**
   * 거래(승인 또는 취소) 하나가 속한 결제. 금액은 {@code totals}로 읽는다.
   *
   * @param checkoutId 승인할 때 보낸 주문번호
   */
  public record Transaction(String paymentId, String checkoutId) {}

  /** 결제 하나에서 지금까지 승인된 금액과 취소된 금액. 승인되지 않은 결제면 둘 다 0이다. */
  public record PaymentTotals(String paymentId, String checkoutId, Money paid, Money cancelled) {}

  public enum WebhookEventType {
    APPROVED,
    CANCELLED,
    PARTIALLY_CANCELLED,
    FAILED,
    UNKNOWN
  }

  /**
   * PG 웹훅에서 읽은 결제 상태 변경.
   *
   * @param checkoutId 승인할 때 보낸 주문번호. PG가 돌려준 값이라, 결제 키를 아직 저장하지 못한 주문도 찾을 수 있다. 모르면 null
   * @param cancelledTotal 지금까지 취소된 금액의 합. 취소가 아니면 null
   */
  public record WebhookEvent(
      String checkoutId,
      String paymentId,
      WebhookEventType type,
      @Nullable Money cancelledTotal,
      Instant occurredAt) {}

  public enum CardType {
    CREDIT,
    CHECK
  }

  /**
   * 발급된 결제 토큰과 카드 정보. 카드 번호 전체는 PG가 주지 않는다.
   *
   * @param billingKey 이후 자동 결제에 쓰는 토큰. 저장할 때 암호화하고 응답에 넣지 않는다.
   * @param cardLast4 카드 번호 끝 4자리.
   * @param expiryMonth 유효기간 월. PG가 주지 않으면 null.
   * @param expiryYear 유효기간 연(4자리). PG가 주지 않으면 null.
   */
  public record BillingKey(
      String billingKey,
      String cardCompany,
      CardType cardType,
      String cardLast4,
      Integer expiryMonth,
      Integer expiryYear,
      Instant issuedAt) {}
}
