package com.trupass.core.domain.payment.client.toss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 토스 테스트 상점에 실제로 붙는 수동 테스트. CI에서는 환경 변수가 없어서 건너뛴다. 테스트 키라 돈은 빠지지 않는다.
 *
 * <p>순서: 빌링키 발급 → 자동결제 → 같은 멱등 키로 재요청(같은 결제) → 일부 취소 → 같은 멱등 키로 취소 재요청(한 번만 취소) → 나머지 취소 → 이미 취소된
 * 결제 전액 취소(성공으로 본다) → 결제 합계와 거래 내역 조회 → 빌링키 삭제 → 삭제한 키로 결제 거절. 실행 방법은 {@code
 * tools/toss-billing-test/README.md}를 본다.
 *
 * <ul>
 *   <li>{@code TOSS_SECRET_KEY}: API 개별 연동 테스트 시크릿 키(test_sk_)
 *   <li>{@code TOSS_LIVE_AUTH_KEY}: 카드 등록창이 돌려준 authKey(한 번만 쓸 수 있다)
 *   <li>{@code TOSS_LIVE_CUSTOMER_KEY}: 카드 등록창을 열 때 쓴 customerKey
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "TOSS_LIVE_AUTH_KEY", matches = ".+")
class TossBillingLiveTest {

  @Test
  void 빌링키_발급부터_자동결제와_취소와_삭제까지() {
    String customerKey = System.getenv("TOSS_LIVE_CUSTOMER_KEY");
    var client = new TossPaymentClient(restClient(), System.getenv("TOSS_SECRET_KEY"));

    var issued =
        client.issueBillingKey(
            new PaymentClientReqDTO.IssueBillingKey(
                System.getenv("TOSS_LIVE_AUTH_KEY"), customerKey));
    // 빌링키는 찍지 않는다.
    System.out.printf(
        "[toss-live] issued: cardCompany=%s cardType=%s cardLast4=%s expiry=%s/%s issuedAt=%s%n",
        issued.cardCompany(),
        issued.cardType(),
        issued.cardLast4(),
        issued.expiryMonth(),
        issued.expiryYear(),
        issued.issuedAt());
    assertThat(issued.billingKey()).isNotBlank();

    String orderId = "tp-live-" + UUID.randomUUID().toString().substring(0, 8);
    var charge =
        new PaymentClientReqDTO.ApproveWithBillingKey(
            issued.billingKey(),
            customerKey,
            orderId,
            "TRUPASS 자동결제 테스트",
            Money.krw(1_000),
            new IdempotencyKey(orderId));

    var approval = client.approveWithBillingKey(charge);
    System.out.printf(
        "[toss-live] approved: orderId=%s amount=%s approvedAt=%s%n",
        approval.checkoutId(), approval.amount(), approval.approvedAt());
    assertThat(approval.checkoutId()).isEqualTo(orderId);
    assertThat(approval.amount()).isEqualTo(Money.krw(1_000));

    var replay = client.approveWithBillingKey(charge);
    System.out.printf(
        "[toss-live] replay same paymentKey=%s%n", replay.paymentId().equals(approval.paymentId()));
    assertThat(replay.paymentId()).isEqualTo(approval.paymentId());

    var partial = cancel(approval.paymentId(), Money.krw(400), orderId + "-c1");
    var cancelled = client.cancel(partial);
    assertThat(cancelled.cancelledAmount()).isEqualTo(Money.krw(400));
    assertThat(cancelled.remainingAmount()).isEqualTo(Money.krw(600));
    assertThat(client.cancel(partial).remainingAmount())
        .as("같은 멱등 키로 다시 불러도 한 번만 취소한다")
        .isEqualTo(Money.krw(600));
    var rest = client.cancel(cancel(approval.paymentId(), null, orderId + "-c2"));
    assertThat(rest.remainingAmount()).isEqualTo(Money.krw(0));
    var again = client.cancel(cancel(approval.paymentId(), null, orderId + "-c3"));
    assertThat(again.remainingAmount()).isEqualTo(Money.krw(0));
    System.out.printf(
        "[toss-live] cancelled: partial=%s rest=%s remaining=%s%n",
        cancelled.cancelledAmount(), rest.cancelledAmount(), again.remainingAmount());

    // 결제 대사가 쓰는 조회. 거래 내역에 바로 나오는지와 합계를 본다.
    var totals = client.totals(approval.paymentId());
    assertThat(totals.paid()).isEqualTo(Money.krw(1_000));
    assertThat(totals.cancelled()).isEqualTo(Money.krw(1_000));
    var transactions =
        client.transactions(
            approval.approvedAt().minus(Duration.ofMinutes(5)),
            approval.approvedAt().plus(Duration.ofMinutes(5)));
    assertThat(transactions)
        .contains(new PaymentClientResDTO.Transaction(approval.paymentId(), orderId));
    System.out.printf("[toss-live] records: transactions=%d%n", transactions.size());

    var revoke = new PaymentClientReqDTO.RevokeBillingKey(issued.billingKey(), customerKey);
    client.revokeBillingKey(revoke);
    client.revokeBillingKey(revoke);
    System.out.println("[toss-live] revoked twice OK");

    String afterRevoke = "tp-live-" + UUID.randomUUID().toString().substring(0, 8);
    assertThatThrownBy(() ->
            client.approveWithBillingKey(
                new PaymentClientReqDTO.ApproveWithBillingKey(
                    issued.billingKey(),
                    customerKey,
                    afterRevoke,
                    "삭제 후 결제",
                    Money.krw(1_000),
                    new IdempotencyKey(afterRevoke))))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);
    System.out.println("[toss-live] charge after revoke rejected OK");
  }

  private static PaymentClientReqDTO.Cancel cancel(String paymentId, Money amount, String key) {
    return new PaymentClientReqDTO.Cancel(
        paymentId, amount, "TRUPASS 취소 테스트", new IdempotencyKey(key));
  }

  private static RestClient restClient() {
    var factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    factory.setReadTimeout(Duration.ofSeconds(65));
    return RestClient.builder()
        .baseUrl("https://api.tosspayments.com")
        .requestFactory(factory)
        .build();
  }
}
