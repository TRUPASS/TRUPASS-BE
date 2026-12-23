package com.trupass.core.domain.payment.client.mock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MockPgClientTest {
  private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

  private final MockPgClient client = new MockPgClient(Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void authKey로_billing_key와_카드_정보를_발급한다() {
    PaymentClientResDTO.BillingKey issued = issue("bln_ok");

    assertThat(issued.billingKey()).startsWith(MockPgClient.BILLING_KEY_PREFIX);
    assertThat(issued.cardCompany()).isEqualTo(MockPgClient.CARD_COMPANY);
    assertThat(issued.cardType()).isEqualTo(PaymentClientResDTO.CardType.CREDIT);
    assertThat(issued.cardLast4()).hasSize(4).containsOnlyDigits();
    assertThat(issued.expiryMonth()).isEqualTo(12);
    assertThat(issued.expiryYear()).isEqualTo(2029);
    assertThat(issued.issuedAt()).isEqualTo(NOW);
    assertThat(client.isActive(issued.billingKey())).isTrue();
  }

  @Test
  void check_접두어면_체크카드로_발급한다() {
    assertThat(issue("check_bln").cardType()).isEqualTo(PaymentClientResDTO.CardType.CHECK);
  }

  @Test
  void 접두어로_PG_실패를_흉내_낸다() {
    assertRejected("fail_bln", PaymentErrorCode.BILLING_KEY_REJECTED);
    assertRejected("timeout_bln", PaymentErrorCode.PG_TIMEOUT);
    assertRejected("error_bln", PaymentErrorCode.PG_UNAVAILABLE);
  }

  @Test
  void 같은_authKey는_한_번만_쓸_수_있다() {
    issue("bln_once");

    assertRejected("bln_once", PaymentErrorCode.BILLING_KEY_REJECTED);
  }

  @Test
  void 다른_결제사가_발급한_토큰은_폐기했다고_답하지_않는다() {
    assertThatThrownBy(() ->
            client.revokeBillingKey(
                new PaymentClientReqDTO.RevokeBillingKey("Z_t5vOvQxrj4499PeiJcjen28", "tp_cus_1")))
        .hasMessage(PaymentErrorCode.PG_UNAVAILABLE.getMessage());
  }

  @Test
  void 폐기는_여러_번_불러도_성공한다() {
    String billingKey = issue("bln_revoke").billingKey();
    var revoke = new PaymentClientReqDTO.RevokeBillingKey(billingKey, "tp_cus_1");

    client.revokeBillingKey(revoke);
    client.revokeBillingKey(revoke);

    assertThat(client.isActive(billingKey)).isFalse();
  }

  @Test
  void 살아_있는_billing_key로_자동결제를_승인한다() {
    String billingKey = issue("bln_pay").billingKey();

    var approval = client.approveWithBillingKey(charge(billingKey, 15_000, "idem-1"));

    assertThat(approval.paymentId()).startsWith(MockPgClient.PAYMENT_ID_PREFIX);
    assertThat(approval.checkoutId()).isEqualTo("chk-0001");
    assertThat(approval.amount()).isEqualTo(Money.krw(15_000));
    assertThat(approval.approvedAt()).isEqualTo(NOW);
  }

  @Test
  void 같은_멱등_키로_다시_보내면_처음_결과를_돌려준다() {
    String billingKey = issue("bln_idem").billingKey();

    var first = client.approveWithBillingKey(charge(billingKey, 15_000, "idem-2"));
    var second = client.approveWithBillingKey(charge(billingKey, 15_000, "idem-2"));

    assertThat(second).isEqualTo(first);
  }

  @Test
  void 폐기한_billing_key나_거절_금액이면_결제를_거절한다() {
    String billingKey = issue("bln_reject").billingKey();
    assertThatThrownBy(() ->
            client.approveWithBillingKey(charge(billingKey, MockPgClient.REJECT_AMOUNT, "idem-3")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);

    client.revokeBillingKey(new PaymentClientReqDTO.RevokeBillingKey(billingKey, "tp_cus_1"));
    assertThatThrownBy(() -> client.approveWithBillingKey(charge(billingKey, 15_000, "idem-4")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);
  }

  @Test
  void 거절된_멱등_키로_다시_보내면_요청이_달라도_처음_거절을_돌려준다() {
    String billingKey = issue("bln_idem_reject").billingKey();
    assertThatThrownBy(() ->
            client.approveWithBillingKey(charge(billingKey, MockPgClient.REJECT_AMOUNT, "idem-7")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);

    assertThatThrownBy(() -> client.approveWithBillingKey(charge(billingKey, 15_000, "idem-7")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);
  }

  @Test
  void 다른_고객의_billing_key로는_결제하지_않는다() {
    String billingKey = issue("bln_owner").billingKey();

    assertThatThrownBy(() ->
            client.approveWithBillingKey(charge(billingKey, "tp_cus_other", 15_000, "idem-5")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);
    assertThat(client.approveWithBillingKey(charge(billingKey, 15_000, "idem-6")).amount())
        .isEqualTo(Money.krw(15_000));
  }

  @Test
  void 부분_취소_뒤_나머지를_전체_취소하고_같은_키는_다시_빼지_않는다() {
    String billingKey = issue("bln_cancel").billingKey();
    String paymentId =
        client.approveWithBillingKey(charge(billingKey, 30_000, "idem-c1")).paymentId();

    var partial = client.cancel(cancel(paymentId, Money.krw(10_000), "변심", "cancel-1"));
    var again = client.cancel(cancel(paymentId, Money.krw(10_000), "변심", "cancel-1"));
    var rest = client.cancel(cancel(paymentId, null, "변심", "cancel-2"));

    assertThat(partial.cancelledAmount()).isEqualTo(Money.krw(10_000));
    assertThat(partial.remainingAmount()).isEqualTo(Money.krw(20_000));
    assertThat(again).isEqualTo(partial);
    assertThat(rest.cancelledAmount()).isEqualTo(Money.krw(20_000));
    assertThat(rest.remainingAmount()).isEqualTo(Money.krw(0));
  }

  @Test
  void 남은_금액보다_많이_취소하거나_없는_결제면_거절한다() {
    String billingKey = issue("bln_cancel_over").billingKey();
    String paymentId =
        client.approveWithBillingKey(charge(billingKey, 10_000, "idem-c2")).paymentId();

    assertThatThrownBy(() -> client.cancel(cancel(paymentId, Money.krw(10_001), "x", "cancel-3")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.CANCEL_AMOUNT_EXCEEDED);
    assertThatThrownBy(() -> client.cancel(cancel("mock_pay_none", null, "x", "cancel-4")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND);
    assertThatThrownBy(() -> client.cancel(cancel(paymentId, null, "fail_pg", "cancel-5")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PG_UNAVAILABLE);
  }

  @Test
  void 부분_취소_금액의_통화가_결제와_다르면_빼지_않고_거절한다() {
    String billingKey = issue("bln_cancel_currency").billingKey();
    String paymentId =
        client.approveWithBillingKey(charge(billingKey, 30_000, "idem-c3")).paymentId();

    assertThatThrownBy(
            () -> client.cancel(cancel(paymentId, new Money(10_000, "USD"), "x", "cancel-6")))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.CANCEL_CURRENCY_MISMATCH);
    assertThat(client.cancel(cancel(paymentId, null, "x", "cancel-7")).cancelledAmount())
        .as("거절한 요청은 남은 금액을 바꾸지 않는다")
        .isEqualTo(Money.krw(30_000));
  }

  @Test
  void 끝난_취소는_같은_키로_실패_사유를_보내도_처음_결과를_돌려준다() {
    String billingKey = issue("bln_cancel_replay").billingKey();
    String paymentId =
        client.approveWithBillingKey(charge(billingKey, 10_000, "idem-c4")).paymentId();
    var first = client.cancel(cancel(paymentId, null, "변심", "cancel-8"));

    assertThat(client.cancel(cancel(paymentId, null, "fail_pg", "cancel-8"))).isEqualTo(first);
  }

  @Test
  void 재시작해도_등록한_카드로_결제하고_지난_결제를_취소한다() {
    String billingKey = issue("bln_restart").billingKey();
    String paymentId =
        client.approveWithBillingKey(charge(billingKey, 30_000, "idem-r1")).paymentId();

    MockPgClient restarted = new MockPgClient(Clock.fixed(NOW, ZoneOffset.UTC));

    assertThat(restarted.approveWithBillingKey(charge(billingKey, 30_000, "idem-r1")).paymentId())
        .as("같은 멱등 키면 재시작한 뒤에도 같은 결제다")
        .isEqualTo(paymentId);
    assertThat(restarted.approveWithBillingKey(charge(billingKey, 15_000, "idem-r2")).amount())
        .isEqualTo(Money.krw(15_000));

    MockPgClient again = new MockPgClient(Clock.fixed(NOW, ZoneOffset.UTC));
    var partial = again.cancel(cancel(paymentId, Money.krw(10_000), "변심", "cancel-r1"));
    assertThat(partial.cancelledAmount()).isEqualTo(Money.krw(10_000));
    assertThat(partial.remainingAmount()).isEqualTo(Money.krw(20_000));
  }

  private static PaymentClientReqDTO.Cancel cancel(
      String paymentId, Money amount, String reason, String idempotencyKey) {
    return new PaymentClientReqDTO.Cancel(
        paymentId, amount, reason, new IdempotencyKey(idempotencyKey));
  }

  private static PaymentClientReqDTO.ApproveWithBillingKey charge(
      String billingKey, long amount, String idempotencyKey) {
    return charge(billingKey, "tp_cus_1", amount, idempotencyKey);
  }

  private static PaymentClientReqDTO.ApproveWithBillingKey charge(
      String billingKey, String customerKey, long amount, String idempotencyKey) {
    return new PaymentClientReqDTO.ApproveWithBillingKey(
        billingKey,
        customerKey,
        "chk-0001",
        "테스트 주문",
        Money.krw(amount),
        new IdempotencyKey(idempotencyKey));
  }

  private PaymentClientResDTO.BillingKey issue(String authKey) {
    return client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey(authKey, "tp_cus_1"));
  }

  private void assertRejected(String authKey, PaymentErrorCode expected) {
    assertThatThrownBy(() -> issue(authKey))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
