package com.trupass.core.domain.merchant.client.duffel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.client.supplier.SupplierContact;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

/** Duffel v2 문서의 요청 · 응답 모양으로 예약 · 결제 · 취소를 확인한다. 외부 API는 부르지 않는다. */
class DuffelMerchantClientTest {
  private static final String BASE = "https://duffel.test";
  private static final String TOKEN = "off_1|USD|40140|561960";
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final IdempotencyKey KEY = IdempotencyKey.of("co_1", "DUFFEL", "PAY");
  private static final SupplierContact CONTACT =
      new SupplierContact("booking@example.com", "+821000000000");
  private static final List<MerchantClientReqDTO.Traveler> TRAVELERS =
      List.of(
          new MerchantClientReqDTO.Traveler(
              "HONG",
              "GILDONG",
              LocalDate.of(1990, 1, 2),
              TravelerGender.MALE,
              "M12345678",
              LocalDate.of(2030, 5, 6),
              "KR"));

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

  /** 지금 환율. 견적 때는 1 USD = 1,400원이었다. */
  private BigDecimal rate = new BigDecimal(1400);

  private final DuffelMerchantClient client =
      new DuffelMerchantClient(
          builder.build(),
          builder.build(),
          "duffel_test_x",
          CONTACT,
          m ->
              Money.krw(m.toDecimal().multiply(rate).setScale(0, RoundingMode.HALF_UP).longValue()),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @AfterEach
  void 예상한_호출을_모두_했다() {
    server.verify();
  }

  // ---------------------------------------------------------------- 견적 · 자리 잡기

  @Test
  void 견적은_고른_offer를_다시_읽어_원화로_주고_공급사_금액을_번호에_적는다() {
    server
        .expect(requestTo(BASE + "/air/offers/off_1"))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Authorization", "Bearer duffel_test_x"))
        .andExpect(header("Duffel-Version", "v2"))
        .andRespond(json(offer("401.40", true)));

    MerchantClientResDTO.Quote quote = client.quote(quoteRequest("DUFFEL_TEST"));

    assertThat(quote.offerId()).isEqualTo(TOKEN);
    assertThat(quote.amount()).isEqualTo(Money.krw(561_960));
    assertThat(quote.expiresAt()).isEqualTo(Instant.parse("2026-12-01T00:20:00Z"));
  }

  @Test
  void 다른_공급사의_항공편은_예약할_수_없다() {
    assertError(() -> client.quote(quoteRequest("KIWI")), MerchantErrorCode.NOT_BOOKABLE);
  }

  @Test
  void 만료된_offer는_찾을_수_없는_상품이다() {
    server
        .expect(requestTo(BASE + "/air/offers/off_1"))
        .andRespond(json(offer("401.40", true).replace("00:20:00Z", "00:00:00Z")));
    assertError(() -> client.quote(quoteRequest("DUFFEL_TEST")), MerchantErrorCode.OFFER_NOT_FOUND);
  }

  @Test
  void 바로_결제해야_하는_표는_주문을_만들지_않고_값만_다시_본다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", true)));
    rate = new BigDecimal(1450);

    MerchantClientResDTO.Hold hold = client.hold(holdRequest(false));

    assertThat(hold.holdId()).isEqualTo(TOKEN);
    assertThat(hold.amount()).as("공급사 금액이 같으면 환율이 달라져도 견적 금액이다").isEqualTo(Money.krw(561_960));
    client.release("DUFFEL", hold.holdId(), KEY);
  }

  @Test
  void 값이_오른_표는_오른_금액을_돌려줘_부르는_쪽이_멈추게_한다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("410.00", false)));
    assertThat(client.hold(holdRequest(false)).amount()).isEqualTo(Money.krw(574_000));
  }

  @Test
  void 나중에_결제할_수_있는_표는_여행자와_함께_결제_없는_주문을_만든다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", false)));
    server
        .expect(requestTo(BASE + "/air/orders"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(
            content()
                .json(
                    """
                    {"data":{"type":"hold","selected_offers":["off_1"],
                      "passengers":[{"id":"pas_1","title":"mr","gender":"m","given_name":"GILDONG",
                        "family_name":"HONG","born_on":"1990-01-02","email":"booking@example.com",
                        "phone_number":"+821000000000",
                        "identity_documents":[{"type":"passport","unique_identifier":"M12345678",
                          "issuing_country_code":"KR","expires_on":"2030-05-06"}]}],
                      "metadata":{"trupass_key":"co_1:DUFFEL:PAY","trupass_krw":"561960",
                        "trupass_price":"USD 40140"}}}
                    """,
                    JsonCompareMode.STRICT))
        .andRespond(json(order(true, null)));

    MerchantClientResDTO.Hold hold = client.hold(holdRequest(false));

    assertThat(hold.holdId()).isEqualTo("ord_1");
    assertThat(hold.amount()).isEqualTo(Money.krw(561_960));
  }

  @Test
  void 자리_잡기를_다시_부르면_새로_만들지_않고_만들어진_주문을_찾는다() {
    server
        .expect(requestTo(BASE + "/air/orders?offer_id=off_1"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(json(orders(order(true, null))));
    assertThat(client.hold(holdRequest(true)).holdId()).isEqualTo("ord_1");

    server.reset();
    server.expect(requestTo(BASE + "/air/orders?offer_id=off_1")).andRespond(json(orders("")));
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", false)));
    assertError(() -> client.hold(holdRequest(true)), MerchantErrorCode.TIMEOUT);
  }

  @Test
  void 결제하지_않은_주문은_취소를_만들고_확정해_자리를_놓는다() {
    expectOrder(order(true, null));
    expectCancellation("0.00", "awaiting_payment");
    expectCancellationConfirm("0.00", "awaiting_payment");
    client.release("DUFFEL", "ord_1", KEY);

    server.reset();
    expectOrder(order(false, null));
    assertError(() -> client.release("DUFFEL", "ord_1", KEY), MerchantErrorCode.REJECTED);
  }

  // ---------------------------------------------------------------- 대금 지급

  @Test
  void 잡아_둔_주문을_주문_금액_그대로_잔액으로_결제한다() {
    expectOrder(order(true, null));
    server
        .expect(requestTo(BASE + "/air/payments"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(
            content()
                .json(
                    """
                    {"data":{"order_id":"ord_1",
                      "payment":{"type":"balance","currency":"USD","amount":"401.40"}}}
                    """,
                    JsonCompareMode.STRICT))
        .andRespond(json("{\"data\":{\"id\":\"pay_1\",\"status\":\"succeeded\"}}"));

    assertThat(client.pay(payRequest("ord_1", false)).amount()).isEqualTo(Money.krw(561_960));
  }

  @Test
  void 바로_결제하는_표는_결제와_함께_주문을_만든다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", true)));
    server
        .expect(requestTo(BASE + "/air/orders"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(
            content()
                .json(
                    """
                    {"data":{"type":"instant","selected_offers":["off_1"],
                      "payments":[{"type":"balance","currency":"USD","amount":"401.40"}]}}
                    """,
                    JsonCompareMode.LENIENT))
        .andRespond(json(order(false, null)));

    assertThat(client.pay(payRequest(TOKEN, false)).amount()).isEqualTo(Money.krw(561_960));
  }

  @Test
  void 결제하기_직전에_값이_올랐으면_주문을_만들지_않는다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.41", true)));
    assertError(() -> client.pay(payRequest(TOKEN, false)), MerchantErrorCode.OFFER_NOT_FOUND);
  }

  @Test
  void 보내기_전_조회가_두_번_실패하면_돈을_보내지_않은_확실한_실패다() {
    for (int i = 0; i < 2; i++) {
      server
          .expect(requestTo(BASE + "/air/offers/off_1"))
          .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    }
    assertError(() -> client.pay(payRequest(TOKEN, false)), MerchantErrorCode.REJECTED);
  }

  @Test
  void 응답을_잃은_결제를_다시_부르면_주문을_찾기만_하고_다시_결제하지_않는다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", true)));
    server
        .expect(requestTo(BASE + "/air/orders"))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    assertError(() -> client.pay(payRequest(TOKEN, false)), MerchantErrorCode.TIMEOUT);

    server.reset();
    server.expect(requestTo(BASE + "/air/orders?offer_id=off_1")).andRespond(json(orders("")));
    assertError(() -> client.pay(payRequest(TOKEN, true)), MerchantErrorCode.TIMEOUT);

    server.reset();
    server
        .expect(requestTo(BASE + "/air/orders?offer_id=off_1"))
        .andRespond(json(orders(order(false, null))));
    assertThatCode(() -> client.pay(payRequest(TOKEN, true))).doesNotThrowAnyException();

    server.reset();
    expectOrder(order(true, null));
    assertError(() -> client.pay(payRequest("ord_1", true)), MerchantErrorCode.TIMEOUT);
  }

  @ParameterizedTest
  @CsvSource({
    "422, offer_no_longer_available, SOLD_OUT",
    "422, offer_expired, OFFER_NOT_FOUND",
    "422, price_changed, OFFER_NOT_FOUND",
    "422, insufficient_balance, REJECTED",
    "429, rate_limit_exceeded, REJECTED",
    // 예약되지 않은 것이 확실하다고 문서에 적힌 응답이다
    "503, service_unavailable, REJECTED",
    // 예약됐을 수 있는 응답이다
    "500, internal_server_error, UNAVAILABLE",
    "502, airline_internal, UNAVAILABLE",
    "504, gateway_timeout, UNAVAILABLE"
  })
  void 주문_실패를_확실한_실패와_모르는_실패로_나눈다(int status, String code, MerchantErrorCode expected) {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", true)));
    server
        .expect(requestTo(BASE + "/air/orders"))
        .andRespond(
            withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    "{\"errors\":[{\"type\":\"x\",\"code\":\""
                        + code
                        + "\",\"message\":\"HONG\"}],\"meta\":{\"request_id\":\"r1\"}}"));
    assertError(() -> client.pay(payRequest(TOKEN, false)), expected);
  }

  @Test
  void 받기만_하고_결과가_없는_응답_202는_모르는_실패다() {
    server.expect(requestTo(BASE + "/air/offers/off_1")).andRespond(json(offer("401.40", true)));
    server
        .expect(requestTo(BASE + "/air/orders"))
        .andRespond(
            withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));
    assertError(() -> client.pay(payRequest(TOKEN, false)), MerchantErrorCode.TIMEOUT);
  }

  // ---------------------------------------------------------------- 확정 · 취소

  @Test
  void 확정은_결제한_주문의_번호와_항공사_예약번호를_준다() {
    server
        .expect(requestTo(BASE + "/air/orders?offer_id=off_1"))
        .andRespond(json(orders(order(false, null))));

    MerchantClientResDTO.Booking booking = client.confirm("DUFFEL", TOKEN, KEY);

    assertThat(booking.bookingId()).isEqualTo("ord_1");
    assertThat(booking.reference()).isEqualTo("7K2M9Q");
  }

  @Test
  void 확정할_주문이_없거나_결제_전이면_대금이_가지_않았다고_단정하지_않는다() {
    server.expect(requestTo(BASE + "/air/orders?offer_id=off_1")).andRespond(json(orders("")));
    assertError(() -> client.confirm("DUFFEL", TOKEN, KEY), MerchantErrorCode.UNAVAILABLE);

    server.reset();
    expectOrder(order(true, null));
    assertError(() -> client.confirm("DUFFEL", "ord_1", KEY), MerchantErrorCode.UNAVAILABLE);
  }

  @Test
  void 취소_견적은_결제한_원화에_환불_비율을_곱한다() {
    rate = new BigDecimal(1500);
    expectOrder(order(false, null));
    expectCancellation("200.70", "balance");

    assertThat(client.quoteCancellation("DUFFEL", "ord_1").refundAmount())
        .isEqualTo(Money.krw(280_980));
  }

  @Test
  void 취소는_견적을_만들고_확정해_돌려받은_금액을_준다() {
    expectOrder(order(false, null));
    expectCancellation("200.70", "balance");
    expectCancellationConfirm("200.70", "balance");

    MerchantClientResDTO.Cancellation cancelled = client.cancel("DUFFEL", "ord_1", KEY);

    assertThat(cancelled.refundedAmount()).isEqualTo(Money.krw(280_980));
    assertThat(cancelled.cancelledAt()).isEqualTo(Instant.parse("2026-12-01T00:00:05Z"));
  }

  @Test
  void 크레딧이나_바우처로_돌려주는_취소는_확정하지_않고_거절한다() {
    expectOrder(order(false, null));
    expectCancellation("200.70", "airline_credits");
    assertError(() -> client.cancel("DUFFEL", "ord_1", KEY), MerchantErrorCode.REJECTED);
  }

  @Test
  void 이미_취소된_주문은_그때_돌려받은_금액을_준다() {
    expectOrder(order(false, cancellation("401.40", "balance", true)));
    assertThat(client.cancel("DUFFEL", "ord_1", KEY).refundedAmount())
        .isEqualTo(Money.krw(561_960));

    server.reset();
    expectOrder(order(false, cancellation("401.40", "voucher", true)));
    assertError(() -> client.cancel("DUFFEL", "ord_1", KEY), MerchantErrorCode.UNAVAILABLE);
  }

  // ---------------------------------------------------------------- 도우미

  private static MerchantClientReqDTO.Quote quoteRequest(String source) {
    return new MerchantClientReqDTO.Quote(
        "DUFFEL",
        new MerchantClientReqDTO.SearchedOffer(source, "off_1"),
        "대한항공 KE703",
        Money.krw(560_000),
        KEY);
  }

  private static MerchantClientReqDTO.Hold holdRequest(boolean again) {
    return new MerchantClientReqDTO.Hold("DUFFEL", TOKEN, 1, TRAVELERS, KEY, again);
  }

  private static MerchantClientReqDTO.Pay payRequest(String holdId, boolean again) {
    return new MerchantClientReqDTO.Pay(
        "DUFFEL", holdId, Money.krw(561_960), TRAVELERS, KEY, again);
  }

  private void expectOrder(String order) {
    server
        .expect(requestTo(BASE + "/air/orders/ord_1"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(json(order));
  }

  private void expectCancellation(String refund, String to) {
    server
        .expect(requestTo(BASE + "/air/order_cancellations"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().json("{\"data\":{\"order_id\":\"ord_1\"}}", JsonCompareMode.STRICT))
        .andRespond(json("{\"data\":" + cancellation(refund, to, false) + "}"));
  }

  private void expectCancellationConfirm(String refund, String to) {
    server
        .expect(requestTo(BASE + "/air/order_cancellations/ore_1/actions/confirm"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(json("{\"data\":" + cancellation(refund, to, true) + "}"));
  }

  private static ResponseCreator json(String body) {
    return withSuccess(body, MediaType.APPLICATION_JSON);
  }

  private static String offer(String amount, boolean instant) {
    return """
    {"data":{"id":"off_1","total_amount":"%s","total_currency":"USD",
      "expires_at":"2026-12-01T00:20:00Z","passengers":[{"id":"pas_1","type":"adult"}],
      "payment_requirements":{"requires_instant_payment":%s},
      "passenger_identity_documents_required":true,
      "supported_passenger_identity_document_types":["passport"]}}
    """
        .formatted(amount, instant);
  }

  private static String order(boolean awaitingPayment, String cancellation) {
    return """
    {"data":{"id":"ord_1","booking_reference":"7K2M9Q","total_amount":"401.40",
      "total_currency":"USD","cancelled_at":%s,"cancellation":%s,
      "payment_status":{"awaiting_payment":%s,"payment_required_by":null},
      "metadata":{"trupass_krw":"561960","trupass_price":"USD 40140"}}}
    """
        .formatted(
            cancellation == null ? "null" : "\"2026-12-01T00:00:05Z\"",
            cancellation,
            awaitingPayment);
  }

  private static String orders(String order) {
    String body = order.strip();
    return body.isEmpty()
        ? "{\"data\":[]}"
        : "{\"data\":[" + body.substring("{\"data\":".length(), body.length() - 1) + "]}";
  }

  private static String cancellation(String refund, String to, boolean confirmed) {
    return """
    {"id":"ore_1","order_id":"ord_1","refund_amount":"%s","refund_currency":"USD",
     "refund_to":"%s","confirmed_at":%s}
    """
        .formatted(refund, to, confirmed ? "\"2026-12-01T00:00:05Z\"" : "null");
  }

  private static void assertError(ThrowingCallable call, MerchantErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
