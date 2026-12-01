package com.trupass.core.domain.payment.client.toss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 토스 문서의 요청·응답 모양으로 매핑과 에러 변환을 확인한다. 외부 API는 부르지 않는다. */
class TossPaymentClientTest {
  private static final String BASE = "https://toss.test";
  private static final String SECRET = "test_sk_dummy";
  private static final String AUTH =
      "Basic "
          + Base64.getEncoder().encodeToString((SECRET + ":").getBytes(StandardCharsets.UTF_8));
  private static final String CUSTOMER_KEY = "tp_cus_0123456789abcdef0123456789abcdef";
  private static final String BILLING_KEY = "bk_test_abc";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final TossPaymentClient client = new TossPaymentClient(builder.build(), SECRET);

  private static final String BILLING_RESPONSE =
      """
      {
        "mId": "tvivarepublica",
        "customerKey": "tp_cus_0123456789abcdef0123456789abcdef",
        "authenticatedAt": "2026-11-30T10:15:30+09:00",
        "method": "카드",
        "billingKey": "bk_test_abc",
        "card": {"issuerCode": "41", "acquirerCode": "41", "number": "43301234****1234",
                 "cardType": "체크", "ownerType": "개인"}
      }
      """;

  private static final String PAYMENT_RESPONSE =
      """
      {
        "paymentKey": "pay_test_1", "orderId": "chk-0001", "status": "DONE",
        "totalAmount": 15000, "approvedAt": "2026-11-30T10:20:00+09:00", "method": "카드"
      }
      """;

  @Test
  void authKey로_빌링키를_발급하고_카드_정보를_매핑한다() {
    server
        .expect(requestTo(BASE + "/v1/billing/authorizations/issue"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", AUTH))
        .andExpect(jsonPath("$.authKey").value("auth_1"))
        .andExpect(jsonPath("$.customerKey").value(CUSTOMER_KEY))
        .andRespond(withSuccess(BILLING_RESPONSE, MediaType.APPLICATION_JSON));

    var issued =
        client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey("auth_1", CUSTOMER_KEY));

    assertThat(issued.billingKey()).isEqualTo(BILLING_KEY);
    assertThat(issued.cardCompany()).isEqualTo("신한");
    assertThat(issued.cardType()).isEqualTo(PaymentClientResDTO.CardType.CHECK);
    assertThat(issued.cardLast4()).isEqualTo("1234");
    assertThat(issued.expiryMonth()).isNull();
    assertThat(issued.expiryYear()).isNull();
    assertThat(issued.issuedAt()).isEqualTo(Instant.parse("2026-11-30T01:15:30Z"));
    server.verify();
  }

  @Test
  void 발급_4xx는_카드_등록_거절이다() {
    server
        .expect(requestTo(BASE + "/v1/billing/authorizations/issue"))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"INVALID_AUTH_KEY\",\"message\":\"x\"}"));

    assertThatThrownBy(() ->
            client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey("used", CUSTOMER_KEY)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.BILLING_KEY_REJECTED));
  }

  @Test
  void 키_오류_401과_5xx는_PG_오류다() {
    server
        .expect(requestTo(BASE + "/v1/billing/authorizations/issue"))
        .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
    assertThatThrownBy(() ->
            client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey("a", CUSTOMER_KEY)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  @Test
  void 응답이_늦으면_PG_TIMEOUT이다() {
    server
        .expect(requestTo(BASE + "/v1/billing/authorizations/issue"))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    assertThatThrownBy(() ->
            client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey("a", CUSTOMER_KEY)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_TIMEOUT));
  }

  @Test
  void 빌링키로_자동결제를_승인한다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", AUTH))
        .andExpect(header("Idempotency-Key", "idem-1"))
        .andExpect(jsonPath("$.customerKey").value(CUSTOMER_KEY))
        .andExpect(jsonPath("$.amount").value(15000))
        .andExpect(jsonPath("$.orderId").value("chk-0001"))
        .andExpect(jsonPath("$.orderName").value("서울-오사카 항공권"))
        .andRespond(withSuccess(PAYMENT_RESPONSE, MediaType.APPLICATION_JSON));

    var approval = client.approveWithBillingKey(approveRequest());

    assertThat(approval.paymentId()).isEqualTo("pay_test_1");
    assertThat(approval.checkoutId()).isEqualTo("chk-0001");
    assertThat(approval.amount()).isEqualTo(Money.krw(15000));
    assertThat(approval.approvedAt()).isEqualTo(Instant.parse("2026-11-30T01:20:00Z"));
    server.verify();
  }

  @Test
  void 자동결제_4xx는_결제_거절이다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"REJECT_CARD_PAYMENT\",\"message\":\"한도초과\"}"));

    assertThatThrownBy(() -> client.approveWithBillingKey(approveRequest()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_REJECTED));
  }

  @Test
  void 멱등_키_처리_중_409는_다시_시도할_수_있는_PG_오류다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(withStatus(HttpStatus.CONFLICT));

    assertThatThrownBy(() -> client.approveWithBillingKey(approveRequest()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  @Test
  void 빌링키를_삭제하고_이미_없는_키도_성공으로_본다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andExpect(method(HttpMethod.DELETE))
        .andExpect(header("Authorization", AUTH))
        .andRespond(withSuccess());
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"ALREADY_REMOVED_BILLING_KEY\",\"message\":\"이미 삭제된 빌링키입니다.\"}"));
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(withStatus(HttpStatus.NOT_FOUND));

    var revoke = new PaymentClientReqDTO.RevokeBillingKey(BILLING_KEY, CUSTOMER_KEY);
    assertThatCode(() -> client.revokeBillingKey(revoke)).doesNotThrowAnyException();
    assertThatCode(() -> client.revokeBillingKey(revoke)).doesNotThrowAnyException();
    assertThatCode(() -> client.revokeBillingKey(revoke)).doesNotThrowAnyException();
    server.verify();
  }

  @Test
  void 삭제의_다른_4xx는_PG_오류다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"INVALID_REQUEST\",\"message\":\"x\"}"));

    var revoke = new PaymentClientReqDTO.RevokeBillingKey(BILLING_KEY, CUSTOMER_KEY);
    assertThatThrownBy(() -> client.revokeBillingKey(revoke))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  @Test
  void 실패_예외에는_빌링키가_든_요청_URL을_남기지_않는다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

    assertThatThrownBy(() ->
            client.revokeBillingKey(
                new PaymentClientReqDTO.RevokeBillingKey(BILLING_KEY, CUSTOMER_KEY)))
        .isInstanceOf(GeneralException.class)
        .satisfies(e -> assertNoBillingKey(e, PaymentErrorCode.PG_TIMEOUT));
    assertThatThrownBy(() ->
            client.approveWithBillingKey(
                new PaymentClientReqDTO.ApproveWithBillingKey(
                    BILLING_KEY,
                    CUSTOMER_KEY,
                    "chk-0001",
                    "주문",
                    Money.krw(15_000),
                    new IdempotencyKey("chk-0001"))))
        .isInstanceOf(GeneralException.class)
        .satisfies(e -> assertNoBillingKey(e, PaymentErrorCode.PG_UNAVAILABLE));
  }

  /** 전역 예외 처리는 5xx 에러의 원인까지 로그에 찍는다. 원인 체인 어디에도 빌링키가 없어야 한다. */
  private static void assertNoBillingKey(Throwable e, PaymentErrorCode expected) {
    assertThat(((GeneralException) e).getErrorCode()).isEqualTo(expected);
    for (Throwable t = e; t != null; t = t.getCause()) {
      assertThat(String.valueOf(t.getMessage())).doesNotContain(BILLING_KEY);
    }
  }

  @Test
  void 라이브_키면_뜨지_않는다() {
    assertThatThrownBy(() -> new TossPaymentClient(RestClient.create(), "live_sk_x"))
        .isInstanceOf(IllegalStateException.class);
  }

  private static PaymentClientReqDTO.ApproveWithBillingKey approveRequest() {
    return new PaymentClientReqDTO.ApproveWithBillingKey(
        BILLING_KEY,
        CUSTOMER_KEY,
        "chk-0001",
        "서울-오사카 항공권",
        Money.krw(15000),
        new IdempotencyKey("idem-1"));
  }
}
