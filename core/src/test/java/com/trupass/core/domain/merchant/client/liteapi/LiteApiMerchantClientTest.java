package com.trupass.core.domain.merchant.client.liteapi;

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

/** LiteAPI v3 문서의 요청 · 응답 모양으로 숙소 예약 · 취소를 확인한다. 외부 API는 부르지 않는다. */
class LiteApiMerchantClientTest {
  private static final String BASE = "https://book.liteapi.test/v3.0";
  private static final String TOKEN = "pre_1|KRW|280000|280000";
  private static final String FIND = BASE + "/bookings?clientReference=trupass-pre_1";
  private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
  private static final IdempotencyKey KEY = IdempotencyKey.of("co_1", "LITEAPI", "PAY");
  private static final List<MerchantClientReqDTO.Traveler> TRAVELERS =
      List.of(traveler("HONG", "GILDONG"), traveler("KIM", "YUNA"));

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final LiteApiMerchantClient client =
      new LiteApiMerchantClient(
          builder.build(),
          builder.build(),
          "sand_x",
          new SupplierContact("booking@example.com", "+821000000000"),
          m ->
              Money.KRW.equals(m.currency())
                  ? m
                  : Money.krw(
                      m.toDecimal()
                          .multiply(new BigDecimal(1400))
                          .setScale(0, RoundingMode.HALF_UP)
                          .longValue()),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @AfterEach
  void 예상한_호출을_모두_했다() {
    server.verify();
  }

  @Test
  void 견적은_고른_방으로_prebook을_만들어_지금_값을_준다() {
    server
        .expect(requestTo(BASE + "/rates/prebook"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-API-Key", "sand_x"))
        .andExpect(
            content()
                .json("{\"offerId\":\"rate_1\",\"usePaymentSdk\":false}", JsonCompareMode.STRICT))
        .andRespond(json(prebook("280000")));

    MerchantClientResDTO.Quote quote = client.quote(quoteRequest("LITEAPI_SANDBOX"));

    assertThat(quote.offerId()).isEqualTo(TOKEN);
    assertThat(quote.amount()).isEqualTo(Money.krw(280_000));
    assertThat(quote.expiresAt()).isNull();
  }

  @Test
  void 다른_공급사의_숙소는_예약할_수_없다() {
    assertError(() -> client.quote(quoteRequest("SERPAPI")), MerchantErrorCode.NOT_BOOKABLE);
  }

  @ParameterizedTest
  @CsvSource({
    "400, 4002, OFFER_NOT_FOUND",
    "400, 4040, OFFER_NOT_FOUND",
    "400, 2001, OFFER_NOT_FOUND",
    "401, 401, REJECTED",
    "500, 5000, UNAVAILABLE"
  })
  void 견적_실패를_나눈다(int status, int code, MerchantErrorCode expected) {
    server.expect(requestTo(BASE + "/rates/prebook")).andRespond(error(status, code));
    assertError(() -> client.quote(quoteRequest("LITEAPI_SANDBOX")), expected);
  }

  @Test
  void 자리_잡기는_prebook_값이_그대로인지만_본다() {
    server.expect(requestTo(BASE + "/prebooks/pre_1")).andRespond(json(prebook("290000")));

    MerchantClientResDTO.Hold hold =
        client.hold(new MerchantClientReqDTO.Hold("LITEAPI", TOKEN, 1, TRAVELERS, KEY, false));

    assertThat(hold.holdId()).isEqualTo(TOKEN);
    assertThat(hold.amount()).as("오른 값이라 부르는 쪽이 멈춘다").isEqualTo(Money.krw(290_000));
    client.release("LITEAPI", TOKEN, KEY);
  }

  @Test
  void 대금_지급은_투숙객_모두를_방_하나에_적고_우리_번호로_예약한다() {
    server
        .expect(requestTo(BASE + "/rates/book"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(
            content()
                .json(
                    """
                    {"prebookId":"pre_1","clientReference":"trupass-pre_1",
                     "holder":{"firstName":"GILDONG","lastName":"HONG",
                       "email":"booking@example.com","phone":"+821000000000"},
                     "guests":[
                       {"occupancyNumber":1,"firstName":"GILDONG","lastName":"HONG",
                        "email":"booking@example.com"},
                       {"occupancyNumber":1,"firstName":"YUNA","lastName":"KIM",
                        "email":"booking@example.com"}],
                     "payment":{"method":"ACC_CREDIT_CARD"},
                     "customTags":{"TRUPASS_KRW":"280000"}}
                    """,
                    JsonCompareMode.STRICT))
        .andRespond(json("{\"data\":" + booking("CONFIRMED", "RFN", "null") + "}"));

    assertThat(client.pay(payRequest(false)).amount()).isEqualTo(Money.krw(280_000));
  }

  @ParameterizedTest
  @CsvSource({
    "400, 4002, REJECTED",
    "400, 4004, REJECTED",
    "429, 429, REJECTED",
    // 예약됐을 수 있는 응답이다
    "400, 2013, UNAVAILABLE",
    "400, 2014, UNAVAILABLE",
    "400, 5000, UNAVAILABLE",
    "502, 0, UNAVAILABLE"
  })
  void 예약_실패를_확실한_실패와_모르는_실패로_나눈다(int status, int code, MerchantErrorCode expected) {
    server.expect(requestTo(BASE + "/rates/book")).andRespond(error(status, code));
    assertError(() -> client.pay(payRequest(false)), expected);
  }

  @Test
  void 이미_예약된_번호면_성공으로_보고_확정_단계에서_찾는다() {
    server.expect(requestTo(BASE + "/rates/book")).andRespond(error(400, 4005));
    assertThatCode(() -> client.pay(payRequest(false))).doesNotThrowAnyException();
  }

  @Test
  void 응답을_잃은_예약을_다시_부르면_찾기만_하고_다시_예약하지_않는다() {
    server
        .expect(requestTo(BASE + "/rates/book"))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    assertError(() -> client.pay(payRequest(false)), MerchantErrorCode.TIMEOUT);

    server.reset();
    server.expect(requestTo(FIND)).andRespond(json("{\"data\":[]}"));
    assertError(() -> client.pay(payRequest(true)), MerchantErrorCode.TIMEOUT);

    server.reset();
    server
        .expect(requestTo(FIND))
        .andRespond(json("{\"data\":[" + booking("CONFIRMED", "RFN", "null") + "]}"));
    assertThatCode(() -> client.pay(payRequest(true))).doesNotThrowAnyException();
  }

  @Test
  void 확정은_우리_번호로_찾은_예약을_주고_없으면_단정하지_않는다() {
    server
        .expect(requestTo(FIND))
        .andExpect(method(HttpMethod.GET))
        .andRespond(json("{\"data\":[" + booking("CONFIRMED", "RFN", "null") + "]}"));
    MerchantClientResDTO.Booking booking = client.confirm("LITEAPI", TOKEN, KEY);
    assertThat(booking.bookingId()).isEqualTo("bk_1");
    assertThat(booking.reference()).isEqualTo("H-778");

    server.reset();
    // 번호가 다른 예약이 섞여 와도 우리 것으로 보지 않는다.
    server
        .expect(requestTo(FIND))
        .andRespond(
            json(
                "{\"data\":["
                    + booking("CONFIRMED", "RFN", "null").replace("trupass-pre_1", "other")
                    + "]}"));
    assertError(() -> client.confirm("LITEAPI", TOKEN, KEY), MerchantErrorCode.UNAVAILABLE);
  }

  @ParameterizedTest
  @CsvSource({
    // 위약금이 아직 붙지 않았다
    "RFN, 2026-12-15 00:00:00, 100000, 280000",
    "RFN, 2026-12-15, 100000, 280000",
    // 위약금이 붙었다
    "RFN, 2026-12-09 00:00:00, 100000, 180000",
    "RFN, 2026-12-09T00:00:00Z, 280000, 0",
    // 읽지 못하는 시각은 붙은 것으로 본다
    "RFN, soon, 100000, 180000",
    "NRFN, 2026-12-15 00:00:00, 0, 0"
  })
  void 취소_견적은_예약의_취소_규정으로_계산한다(String tag, String from, long fee, long refund) {
    expectBooking(
        booking("CONFIRMED", tag, "null")
            .replace("2026-12-15 00:00:00", from)
            .replace("\"amount\":100000", "\"amount\":" + fee));
    assertThat(client.quoteCancellation("LITEAPI", "bk_1").refundAmount())
        .isEqualTo(Money.krw(refund));
  }

  @Test
  void 취소는_응답에_적힌_환불액을_준다() {
    expectBooking(booking("CONFIRMED", "RFN", "null"));
    server
        .expect(requestTo(BASE + "/bookings/bk_1"))
        .andExpect(method(HttpMethod.PUT))
        .andRespond(
            json(
                """
                {"data":{"bookingId":"bk_1","status":"CANCELLED_WITH_CHARGES",
                  "cancellation_fee":100000,"refund_amount":180000,"currency":"KRW"}}
                """));
    assertThat(client.cancel("LITEAPI", "bk_1", KEY).refundedAmount())
        .isEqualTo(Money.krw(180_000));
  }

  @ParameterizedTest
  @CsvSource({"40906, UNAVAILABLE", "40901, REJECTED"})
  void 취소_409는_나중에_다시_부를_것과_거절을_나눈다(int code, MerchantErrorCode expected) {
    expectBooking(booking("CONFIRMED", "RFN", "null"));
    server
        .expect(requestTo(BASE + "/bookings/bk_1"))
        .andExpect(method(HttpMethod.PUT))
        .andRespond(error(409, code));
    assertError(() -> client.cancel("LITEAPI", "bk_1", KEY), expected);
  }

  @Test
  void 이미_취소된_예약은_예약에_적힌_환불액을_쓰고_분명하지_않으면_모르는_결과다() {
    expectBooking(booking("CANCELLED", "RFN", "280000"));
    assertThat(client.cancel("LITEAPI", "bk_1", KEY).refundedAmount())
        .isEqualTo(Money.krw(280_000));

    server.reset();
    expectBooking(booking("CANCELLED", "RFN", "0"));
    assertError(() -> client.cancel("LITEAPI", "bk_1", KEY), MerchantErrorCode.UNAVAILABLE);
  }

  // ---------------------------------------------------------------- 도우미

  private static MerchantClientReqDTO.Traveler traveler(String family, String given) {
    return new MerchantClientReqDTO.Traveler(
        family, given, LocalDate.of(1990, 1, 2), TravelerGender.FEMALE, null, null, null);
  }

  private static MerchantClientReqDTO.Quote quoteRequest(String source) {
    return new MerchantClientReqDTO.Quote(
        "LITEAPI",
        new MerchantClientReqDTO.SearchedOffer(source, "rate_1"),
        "도쿄 호텔 2박",
        Money.krw(280_000),
        KEY);
  }

  private static MerchantClientReqDTO.Pay payRequest(boolean again) {
    return new MerchantClientReqDTO.Pay(
        "LITEAPI", TOKEN, Money.krw(280_000), TRAVELERS, KEY, again);
  }

  private void expectBooking(String booking) {
    server
        .expect(requestTo(BASE + "/bookings/bk_1"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(json("{\"data\":" + booking + "}"));
  }

  private static ResponseCreator json(String body) {
    return withSuccess(body, MediaType.APPLICATION_JSON);
  }

  private static ResponseCreator error(int status, int code) {
    return withStatus(HttpStatus.valueOf(status))
        .contentType(MediaType.APPLICATION_JSON)
        .body(code == 0 ? "bad gateway" : "{\"error\":{\"code\":" + code + ",\"message\":\"x\"}}");
  }

  private static String prebook(String price) {
    return "{\"data\":{\"prebookId\":\"pre_1\",\"price\":" + price + ",\"currency\":\"KRW\"}}";
  }

  private static String booking(String status, String tag, String refunded) {
    return """
    {"bookingId":"bk_1","clientReference":"trupass-pre_1","status":"%s",
     "hotelConfirmationCode":"H-778","price":280000,"currency":"KRW","amountRefunded":%s,
     "cancellationPolicies":{"refundableTag":"%s","cancelPolicyInfos":[
       {"cancelTime":"2026-12-15 00:00:00","amount":100000,"type":"amount","timezone":"GMT",
        "currency":"KRW"}]},
     "customTags":{"TRUPASS_KRW":"280000"}}
    """
        .formatted(status, refunded, tag);
  }

  private static void assertError(ThrowingCallable call, MerchantErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
