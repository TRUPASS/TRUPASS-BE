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

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import com.trupass.core.global.web.CheckoutContextInterceptor;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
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

  @ParameterizedTest
  @CsvSource({
    "403, REJECT_CARD_PAYMENT, PAYMENT_REJECTED",
    "403, REJECT_ACCOUNT_PAYMENT, PAYMENT_REJECTED",
    "403, REJECT_CARD_COMPANY, PAYMENT_REJECTED",
    "403, EXCEED_MAX_AUTH_COUNT, PAYMENT_REJECTED",
    "403, KYC_BLOCKED, PAYMENT_REJECTED",
    "403, INCORRECT_BASIC_AUTH_FORMAT, PG_UNAVAILABLE",
    "403, FORBIDDEN_REQUEST, PG_UNAVAILABLE",
    "401, UNAUTHORIZED_KEY, PG_UNAVAILABLE",
    "401, REJECT_CARD_PAYMENT, PG_UNAVAILABLE",
    "500, REJECT_CARD_PAYMENT, PG_UNAVAILABLE"
  })
  void 자동결제_403은_토스_에러_코드로_카드_거절과_키_문제를_가른다(int status, String code, PaymentErrorCode expected) {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(
            withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"" + code + "\",\"message\":\"x\"}"));

    assertThatThrownBy(() -> client.approveWithBillingKey(approveRequest()))
        .isInstanceOfSatisfying(
            GeneralException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "<html>Forbidden</html>", "{}"})
  void 토스_에러_코드가_없는_403은_거절로_보지_않는다(String body) {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(
            withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(body));

    assertThatThrownBy(() -> client.approveWithBillingKey(approveRequest()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  @Test
  void 카드사가_403으로_거절한_등록은_카드_등록_거절이다() {
    server
        .expect(requestTo(BASE + "/v1/billing/authorizations/issue"))
        .andRespond(
            withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"REJECT_CARD_COMPANY\",\"message\":\"x\"}"));

    assertThatThrownBy(() ->
            client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey("a", CUSTOMER_KEY)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.BILLING_KEY_REJECTED));
  }

  /** 운영에서 쓰는 RestClient처럼 나가는 호출을 적는 인터셉터를 붙인다. 빌링키는 주소에 실려 나가지만 로그에는 없어야 한다. */
  @Test
  void 결제와_삭제에_쓴_빌링키를_로그에_남기지_않는다() {
    RestClient.Builder logged =
        RestClient.builder().baseUrl(BASE).requestInterceptor(new CheckoutContextInterceptor());
    MockRestServiceServer toss = MockRestServiceServer.bindTo(logged).build();
    TossPaymentClient loggedClient = new TossPaymentClient(logged.build(), SECRET);
    String url = BASE + "/v1/billing/" + BILLING_KEY;
    toss.expect(requestTo(url))
        .andRespond(withSuccess(PAYMENT_RESPONSE, MediaType.APPLICATION_JSON));
    toss.expect(requestTo(url)).andRespond(withException(new SocketTimeoutException("timed out")));
    toss.expect(requestTo(url)).andRespond(withStatus(HttpStatus.FORBIDDEN));
    toss.expect(requestTo(url)).andRespond(withSuccess());
    toss.expect(requestTo(url)).andRespond(withException(new SocketTimeoutException("timed out")));
    var revoke = new PaymentClientReqDTO.RevokeBillingKey(BILLING_KEY, CUSTOMER_KEY);

    Logger root = (Logger) LoggerFactory.getLogger("com.trupass");
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    root.addAppender(appender);
    try {
      loggedClient.approveWithBillingKey(approveRequest());
      assertThatThrownBy(() -> loggedClient.approveWithBillingKey(approveRequest()))
          .isInstanceOf(GeneralException.class);
      assertThatThrownBy(() -> loggedClient.approveWithBillingKey(approveRequest()))
          .isInstanceOf(GeneralException.class);
      loggedClient.revokeBillingKey(revoke);
      assertThatThrownBy(() -> loggedClient.revokeBillingKey(revoke))
          .isInstanceOf(GeneralException.class);
    } finally {
      root.detachAppender(appender);
    }

    toss.verify();
    List<String> lines = appender.list.stream().map(TossPaymentClientTest::everything).toList();
    assertThat(lines)
        .filteredOn(line -> line.contains("outbound http call"))
        .hasSize(5)
        .allSatisfy(line -> assertThat(line).contains("url=\"" + BASE + "/v1/billing/-\""));
    assertThat(lines).allSatisfy(line -> assertThat(line).doesNotContain(BILLING_KEY));
  }

  /** 로그 한 줄에 남는 모든 글: 메시지 · 키-값 · 예외와 그 원인의 메시지. */
  private static String everything(ILoggingEvent event) {
    StringBuilder text = new StringBuilder(event.getFormattedMessage());
    if (event.getKeyValuePairs() != null) {
      event.getKeyValuePairs().forEach(pair -> text.append(' ').append(pair));
    }
    for (IThrowableProxy t = event.getThrowableProxy(); t != null; t = t.getCause()) {
      text.append(' ').append(t.getMessage());
    }
    return text.toString();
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

  // ---------------------------------------------------------------- 취소

  private static final String CANCEL_URL = BASE + "/v1/payments/pay_test_1/cancel";

  private static String cancelled(String status, long balance, long lastCancel) {
    return """
    {
      "paymentKey": "pay_test_1", "orderId": "chk-0001", "status": "%s",
      "totalAmount": 15000, "balanceAmount": %d,
      "cancels": [
        {"cancelAmount": 1000, "canceledAt": "2026-11-30T10:30:00+09:00", "cancelStatus": "DONE"},
        {"cancelAmount": %d, "canceledAt": "2026-11-30T11:00:00+09:00", "cancelStatus": "DONE"}
      ]
    }
    """
        .formatted(status, balance, lastCancel);
  }

  private static PaymentClientReqDTO.Cancel cancelRequest(Money amount) {
    return new PaymentClientReqDTO.Cancel(
        "pay_test_1", amount, "주문 되돌리기", new IdempotencyKey("co_1:trupass:REFUND"));
  }

  @Test
  void 결제_취소를_지원한다() {
    assertThat(client.supportsCancel()).isTrue();
  }

  @Test
  void 부분_취소는_금액과_멱등_키를_보내고_마지막_취소와_남은_금액을_돌려준다() {
    server
        .expect(requestTo(CANCEL_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", AUTH))
        .andExpect(header("Idempotency-Key", "co_1:trupass:REFUND"))
        .andExpect(jsonPath("$.cancelReason").value("주문 되돌리기"))
        .andExpect(jsonPath("$.cancelAmount").value(4000))
        .andRespond(
            withSuccess(cancelled("PARTIAL_CANCELED", 10000, 4000), MediaType.APPLICATION_JSON));

    var result = client.cancel(cancelRequest(Money.krw(4000)));

    assertThat(result.paymentId()).isEqualTo("pay_test_1");
    assertThat(result.cancelledAmount()).isEqualTo(Money.krw(4000));
    assertThat(result.remainingAmount()).isEqualTo(Money.krw(10000));
    assertThat(result.cancelledAt()).isEqualTo(Instant.parse("2026-11-30T02:00:00Z"));
    server.verify();
  }

  @Test
  void 전액_취소는_금액을_보내지_않는다() {
    server
        .expect(requestTo(CANCEL_URL))
        .andExpect(jsonPath("$.cancelAmount").doesNotExist())
        .andRespond(withSuccess(cancelled("CANCELED", 0, 14000), MediaType.APPLICATION_JSON));

    assertThat(client.cancel(cancelRequest(null)).remainingAmount()).isEqualTo(Money.krw(0));
    server.verify();
  }

  @Test
  void 이미_전부_취소된_결제의_전액_취소는_조회한_결과로_성공한다() {
    respondCancelError(HttpStatus.BAD_REQUEST, "ALREADY_CANCELED_PAYMENT");
    server
        .expect(requestTo(BASE + "/v1/payments/pay_test_1"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess(cancelled("CANCELED", 0, 14000), MediaType.APPLICATION_JSON));

    var result = client.cancel(cancelRequest(null));

    assertThat(result.cancelledAmount()).isEqualTo(Money.krw(15000));
    assertThat(result.remainingAmount()).isEqualTo(Money.krw(0));
    server.verify();
  }

  @Test
  void 이미_전부_취소된_결제의_부분_취소는_거절이다() {
    respondCancelError(HttpStatus.BAD_REQUEST, "ALREADY_CANCELED_PAYMENT");

    assertCancelFails(Money.krw(4000), PaymentErrorCode.CANCEL_REJECTED);
    server.verify();
  }

  @ParameterizedTest
  @CsvSource({
    "404, NOT_FOUND_PAYMENT, PAYMENT_NOT_FOUND",
    "403, NOT_CANCELABLE_AMOUNT, CANCEL_AMOUNT_EXCEEDED",
    "403, EXCEED_CANCEL_LIMIT, CANCEL_AMOUNT_EXCEEDED",
    "403, NOT_CANCELABLE_PAYMENT, CANCEL_REJECTED",
    "403, NOT_ALLOWED_PARTIAL_REFUND, CANCEL_REJECTED",
    "403, FORBIDDEN_CONSECUTIVE_REQUEST, PG_UNAVAILABLE",
    "409, IDEMPOTENT_REQUEST_PROCESSING, PG_UNAVAILABLE",
    "401, UNAUTHORIZED_KEY, PG_UNAVAILABLE",
    "500, FAILED_INTERNAL_SYSTEM_PROCESSING, PG_UNAVAILABLE",
    "429, TOO_MANY_REQUESTS, PG_UNAVAILABLE",
  })
  void 취소_실패를_우리_에러_코드로_바꾼다(int status, String tossCode, PaymentErrorCode expected) {
    respondCancelError(HttpStatus.valueOf(status), tossCode);

    assertCancelFails(Money.krw(4000), expected);
  }

  @ParameterizedTest
  @CsvSource({
    "500, PG_UNAVAILABLE",
    "401, PG_UNAVAILABLE",
    "400, CANCEL_REJECTED",
    "404, PAYMENT_NOT_FOUND"
  })
  void 취소_오류에_본문이나_코드가_없어도_상태로_분류한다(int status, PaymentErrorCode expected) {
    server.expect(requestTo(CANCEL_URL)).andRespond(withStatus(HttpStatus.valueOf(status)));
    server
        .expect(requestTo(CANCEL_URL))
        .andRespond(
            withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}"));

    assertCancelFails(Money.krw(4000), expected);
    assertCancelFails(Money.krw(4000), expected);
  }

  @Test
  void 자동결제_429는_거절이_아니라_다시_시도할_수_있는_PG_오류다() {
    server
        .expect(requestTo(BASE + "/v1/billing/" + BILLING_KEY))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

    assertThatThrownBy(() -> client.approveWithBillingKey(approveRequest()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  @Test
  void 취소_응답이_늦으면_PG_TIMEOUT이고_원화가_아니면_부르지_않는다() {
    server
        .expect(requestTo(CANCEL_URL))
        .andRespond(withException(new SocketTimeoutException("read timed out")));

    assertCancelFails(Money.krw(4000), PaymentErrorCode.PG_TIMEOUT);
    assertCancelFails(new Money(10, "USD"), PaymentErrorCode.CANCEL_CURRENCY_MISMATCH);
    server.verify();
  }

  private void respondCancelError(HttpStatus status, String code) {
    server
        .expect(requestTo(CANCEL_URL))
        .andRespond(
            withStatus(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"" + code + "\",\"message\":\"x\"}"));
  }

  private void assertCancelFails(Money amount, PaymentErrorCode expected) {
    assertThatThrownBy(() -> client.cancel(cancelRequest(amount)))
        .isInstanceOfSatisfying(
            GeneralException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
  }

  // ---------------------------------------------------------------- 웹훅

  private static PaymentClientReqDTO.Webhook webhook(String body) {
    return new PaymentClientReqDTO.Webhook(Map.of(), body.getBytes(StandardCharsets.UTF_8));
  }

  private static String statusChanged(String paymentKey, String status) {
    return """
    {"eventType": "PAYMENT_STATUS_CHANGED", "createdAt": "2026-11-30T10:20:00.000000",
     "data": {"paymentKey": "%s", "status": "%s"}}
    """
        .formatted(paymentKey, status);
  }

  @Test
  void 웹훅_상태는_본문이_아니라_다시_조회한_값이다() {
    server
        .expect(requestTo(BASE + "/v1/payments/pay_test_1"))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", AUTH))
        .andRespond(withSuccess(PAYMENT_RESPONSE, MediaType.APPLICATION_JSON));

    var event = client.parseWebhook(webhook(statusChanged("pay_test_1", "CANCELED")));

    assertThat(event.type()).isEqualTo(PaymentClientResDTO.WebhookEventType.APPROVED);
    assertThat(event.checkoutId()).isEqualTo("chk-0001");
    assertThat(event.paymentId()).isEqualTo("pay_test_1");
    assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-11-30T01:20:00Z"));
    server.verify();
  }

  @ParameterizedTest
  @CsvSource({
    "CANCELED, 0, CANCELLED, 15000",
    "PARTIAL_CANCELED, 10000, PARTIALLY_CANCELLED, 5000"
  })
  void 취소된_결제의_웹훅은_지금까지_취소된_금액을_함께_알린다(
      String tossStatus,
      long balance,
      PaymentClientResDTO.WebhookEventType expected,
      long cancelledTotal) {
    server
        .expect(requestTo(BASE + "/v1/payments/pay_test_1"))
        .andRespond(withSuccess(cancelled(tossStatus, balance, 4000), MediaType.APPLICATION_JSON));

    var event = client.parseWebhook(webhook(statusChanged("pay_test_1", "DONE")));

    assertThat(event.type()).isEqualTo(expected);
    assertThat(event.cancelledTotal()).isEqualTo(Money.krw(cancelledTotal));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "not json",
        "",
        "[]",
        "{\"eventType\":\"DEPOSIT_CALLBACK\",\"data\":{\"paymentKey\":\"pay_test_1\"}}",
        "{\"eventType\":\"PAYMENT_STATUS_CHANGED\",\"data\":{}}",
        "{\"eventType\":\"PAYMENT_STATUS_CHANGED\",\"data\":{\"paymentKey\":\"../billing/x\"}}",
      })
  void 다루지_않는_웹훅은_조회하지_않고_무시한다(String body) {
    assertThat(client.parseWebhook(webhook(body)).type())
        .isEqualTo(PaymentClientResDTO.WebhookEventType.UNKNOWN);
    server.verify();
  }

  @Test
  void 토스에_없는_결제의_웹훅은_무시하고_조회가_실패하면_다시_받게_던진다() {
    server
        .expect(requestTo(BASE + "/v1/payments/pay_forged"))
        .andRespond(withStatus(HttpStatus.NOT_FOUND));
    server
        .expect(requestTo(BASE + "/v1/payments/pay_test_1"))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

    assertThat(client.parseWebhook(webhook(statusChanged("pay_forged", "CANCELED"))).type())
        .isEqualTo(PaymentClientResDTO.WebhookEventType.UNKNOWN);
    assertThatThrownBy(() -> client.parseWebhook(webhook(statusChanged("pay_test_1", "CANCELED"))))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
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

  // ---------------------------------------------------------------- 결제 대사

  private static final Instant DAY_START = Instant.parse("2026-11-29T15:00:00Z");
  private static final Instant DAY_END = Instant.parse("2026-11-30T15:00:00Z");
  private static final String TRANSACTIONS =
      "/v1/transactions?startDate=2026-11-30T00:00:00&endDate=2026-11-30T23:59:59&limit=1000";

  @Test
  void 하루의_거래를_한국_시간으로_조회한다() {
    server
        .expect(requestTo(BASE + TRANSACTIONS))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", AUTH))
        .andRespond(
            withSuccess(
                """
                [
                  {"mId": "tvivarepublica", "transactionKey": "t1", "paymentKey": "pay_1",
                   "orderId": "co_1", "method": "카드", "status": "DONE",
                   "transactionAt": "2026-11-30T10:20:00+09:00", "currency": "KRW", "amount": 1000},
                  {"mId": "tvivarepublica", "transactionKey": "t2", "paymentKey": "pay_1",
                   "orderId": "co_1", "method": "카드", "status": "CANCELED",
                   "transactionAt": "2026-11-30T11:20:00+09:00", "currency": "KRW", "amount": 1000}
                ]
                """,
                MediaType.APPLICATION_JSON));

    assertThat(client.transactions(DAY_START, DAY_END))
        .hasSize(2)
        .containsOnly(new PaymentClientResDTO.Transaction("pay_1", "co_1"));
    server.verify();
  }

  @Test
  void 거래가_한_번에_다_오지_않으면_마지막_거래_다음부터_이어_받는다() {
    server
        .expect(requestTo(BASE + TRANSACTIONS))
        .andRespond(withSuccess(transactions(0, 1_000), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + TRANSACTIONS + "&startingAfter=t999"))
        .andRespond(withSuccess(transactions(1_000, 3), MediaType.APPLICATION_JSON));

    assertThat(client.transactions(DAY_START, DAY_END))
        .hasSize(1_003)
        .doesNotHaveDuplicates()
        .contains(new PaymentClientResDTO.Transaction("pay_1002", "co_1002"));
    server.verify();
  }

  @Test
  void 다음_쪽이_같은_거래에서_멈추면_일부만_돌려주지_않고_실패한다() {
    server
        .expect(requestTo(BASE + TRANSACTIONS))
        .andRespond(withSuccess(transactions(0, 1_000), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + TRANSACTIONS + "&startingAfter=t999"))
        .andRespond(withSuccess(transactions(0, 1_000), MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.transactions(DAY_START, DAY_END))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PG_UNAVAILABLE));
  }

  private static String transactions(int from, int count) {
    return IntStream.range(from, from + count)
        .mapToObj(i ->
            "{\"transactionKey\":\"t%d\",\"paymentKey\":\"pay_%d\",\"orderId\":\"co_%d\"}"
                .formatted(i, i, i))
        .collect(Collectors.joining(",", "[", "]"));
  }

  @ParameterizedTest
  @CsvSource({
    "DONE, 15000, 15000, 0",
    "PARTIAL_CANCELED, 11000, 15000, 4000",
    "CANCELED, 0, 15000, 15000",
    "ABORTED, 0, 0, 0",
    "IN_PROGRESS, 15000, 0, 0"
  })
  void 결제의_지금까지_합계를_상태와_남은_금액으로_읽는다(String status, long balance, long paid, long cancelled) {
    server
        .expect(requestTo(BASE + "/v1/payments/pay_test_1"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                """
                {"paymentKey": "pay_test_1", "orderId": "co_1", "status": "%s",
                 "totalAmount": 15000, "balanceAmount": %d}
                """
                    .formatted(status, balance),
                MediaType.APPLICATION_JSON));

    assertThat(client.totals("pay_test_1"))
        .isEqualTo(
            new PaymentClientResDTO.PaymentTotals(
                "pay_test_1", "co_1", Money.krw(paid), Money.krw(cancelled)));
  }

  @Test
  void 토스에_없는_결제의_합계는_PAYMENT404_1이다() {
    server
        .expect(requestTo(BASE + "/v1/payments/pay_none"))
        .andRespond(
            withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"NOT_FOUND_PAYMENT\",\"message\":\"x\"}"));

    assertThatThrownBy(() -> client.totals("pay_none"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
  }
}
