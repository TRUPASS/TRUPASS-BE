package com.trupass.core.domain.merchant.client.mock;

import static org.assertj.core.api.Assertions.assertThat;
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
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** mock-merchant HTTP 계약: 경로, 멱등키 헤더, 응답 변환, 에러 코드 변환. */
class MockMerchantClientTest {
  private static final String BASE = "http://mock-merchant.test";
  private static final IdempotencyKey KEY = IdempotencyKey.of("co_1", "A", "HOLD");

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MockMerchantClient client = new MockMerchantClient(builder.build(), "A", "B");

  @Test
  void 요청한_카테고리의_판매자_상품만_모은다() {
    server
        .expect(requestTo(BASE + "/merchants"))
        .andRespond(
            withSuccess(
                """
                [{"merchantId":"A","name":"항공","category":"FLIGHT"},
                 {"merchantId":"B","name":"숙소","category":"STAY"}]
                """,
                MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/merchants/B/offers"))
        .andRespond(
            withSuccess(
                """
                [{"offerId":"B-1","merchantId":"B","category":"STAY","title":"호텔",
                  "amount":120000,"currency":"KRW","stock":3}]
                """,
                MediaType.APPLICATION_JSON));

    List<MerchantClientResDTO.Offer> offers =
        client.searchOffers(
            new MerchantClientReqDTO.SearchOffers("도쿄", null, null, 1, Set.of(OfferCategory.STAY)));

    assertThat(offers)
        .singleElement()
        .satisfies(offer -> {
          assertThat(offer.offerId()).isEqualTo("B-1");
          assertThat(offer.merchantId()).isEqualTo("B");
          assertThat(offer.price()).isEqualTo(Money.krw(120_000));
        });
    server.verify();
  }

  @Test
  void 견적은_멱등키_헤더와_상품_이름_금액을_보내고_판매자가_부른_금액을_돌려준다() {
    IdempotencyKey key = IdempotencyKey.of("co_1", "B", "QUOTE");
    server
        .expect(requestTo(BASE + "/merchants/B/quotes"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header(IdempotencyKey.HEADER, key.value()))
        .andExpect(
            content()
                .json(
                    "{\"title\":\"도쿄 호텔 2박\",\"amount\":280000,\"currency\":\"KRW\"}",
                    JsonCompareMode.STRICT))
        .andRespond(
            withSuccess(
                """
                {"offerId":"Q-B-1","merchantId":"B","category":"STAY","title":"도쿄 호텔 2박",
                 "amount":300000,"currency":"KRW","expiresAt":"2026-12-01T00:15:00Z"}
                """,
                MediaType.APPLICATION_JSON));

    MerchantClientResDTO.Quote quote =
        client.quote(
            new MerchantClientReqDTO.Quote(
                "B",
                new MerchantClientReqDTO.SearchedOffer("LITEAPI_SANDBOX", "x"),
                "도쿄 호텔 2박",
                Money.krw(280_000),
                key));

    assertThat(quote.offerId()).isEqualTo("Q-B-1");
    assertThat(quote.category()).isEqualTo(OfferCategory.STAY);
    assertThat(quote.amount()).isEqualTo(Money.krw(300_000));
    assertThat(quote.expiresAt()).isEqualTo(Instant.parse("2026-12-01T00:15:00Z"));
    server.verify();
  }

  @Test
  void hold는_멱등키_헤더와_본문을_보내고_잡은_금액을_돌려준다() {
    server
        .expect(requestTo(BASE + "/merchants/A/holds"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header(IdempotencyKey.HEADER, KEY.value()))
        .andExpect(content().json("{\"offerId\":\"A-1\",\"quantity\":2}", JsonCompareMode.STRICT))
        .andRespond(
            withSuccess(
                """
                {"holdId":"h1","merchantId":"A","offerId":"A-1","quantity":2,"amount":300000,
                 "currency":"KRW","status":"HELD","expiresAt":"2026-12-01T00:10:00Z"}
                """,
                MediaType.APPLICATION_JSON));

    MerchantClientResDTO.Hold hold =
        client.hold(new MerchantClientReqDTO.Hold("A", "A-1", 2, List.of(), KEY, false));

    assertThat(hold.holdId()).isEqualTo("h1");
    assertThat(hold.amount()).isEqualTo(Money.krw(300_000));
    assertThat(hold.expiresAt()).isEqualTo(Instant.parse("2026-12-01T00:10:00Z"));
    server.verify();
  }

  @Test
  void pay_confirm_cancel_release는_각자의_경로로_보낸다() {
    server
        .expect(requestTo(BASE + "/holds/h1/pay"))
        .andExpect(header(IdempotencyKey.HEADER, KEY.value()))
        .andExpect(content().json("{\"amount\":300000,\"currency\":\"KRW\"}"))
        .andRespond(withSuccess(hold("PAID"), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/holds/h1/confirm"))
        .andExpect(header(IdempotencyKey.HEADER, KEY.value()))
        .andRespond(withSuccess(booking("CONFIRMED"), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/bookings/b1/cancel"))
        .andExpect(header(IdempotencyKey.HEADER, KEY.value()))
        .andRespond(withSuccess(booking("CANCELLED"), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/holds/h1/release"))
        .andExpect(header(IdempotencyKey.HEADER, KEY.value()))
        .andRespond(withSuccess(hold("RELEASED"), MediaType.APPLICATION_JSON));

    assertThat(
            client
                .pay(
                    new MerchantClientReqDTO.Pay(
                        "A", "h1", Money.krw(300_000), List.of(), KEY, false))
                .amount())
        .isEqualTo(Money.krw(300_000));
    assertThat(client.confirm("A", "h1", KEY).bookingId()).isEqualTo("b1");
    assertThat(client.cancel("A", "b1", KEY).refundedAmount())
        .as("예약 금액이 아니라 돌려준 금액이다")
        .isEqualTo(Money.krw(270_000));
    client.release("A", "h1", KEY);
    server.verify();
  }

  @Test
  void 취소_견적은_예약을_바꾸지_않는_조회로_묻는다() {
    server
        .expect(requestTo(BASE + "/bookings/b1/cancellation"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                """
                {"bookingId":"b1","refundAmount":270000,"feeAmount":30000,"currency":"KRW",
                 "freeUntil":"2026-12-02T00:00:00Z"}
                """,
                MediaType.APPLICATION_JSON));

    assertThat(client.quoteCancellation("A", "b1").refundAmount()).isEqualTo(Money.krw(270_000));
    server.verify();
  }

  @Test
  void 에러_응답을_판매자_에러_코드로_바꾼다() {
    assertMapped(HttpStatus.CONFLICT, "SOLD_OUT", MerchantErrorCode.SOLD_OUT);
    assertMapped(HttpStatus.GONE, "HOLD_EXPIRED", MerchantErrorCode.HOLD_EXPIRED);
    assertMapped(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", MerchantErrorCode.OFFER_NOT_FOUND);
    assertMapped(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", MerchantErrorCode.REJECTED);
    assertMapped(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", MerchantErrorCode.UNAVAILABLE);
    assertMapped(HttpStatus.INTERNAL_SERVER_ERROR, "ERROR_500", MerchantErrorCode.UNAVAILABLE);
    assertMapped(HttpStatus.GATEWAY_TIMEOUT, "TIMEOUT", MerchantErrorCode.TIMEOUT);
  }

  @Test
  void 읽기_시간_초과는_TIMEOUT_연결_실패는_UNAVAILABLE이다() {
    server
        .expect(requestTo(BASE + "/merchants/A/holds"))
        .andRespond(withException(new SocketTimeoutException("read timed out")));
    assertThatThrownBy(
            () -> client.hold(new MerchantClientReqDTO.Hold("A", "A-1", 1, List.of(), KEY, false)))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(MerchantErrorCode.TIMEOUT);

    server.reset();
    server
        .expect(requestTo(BASE + "/merchants/A/holds"))
        .andRespond(withException(new ConnectException("refused")));
    assertThatThrownBy(
            () -> client.hold(new MerchantClientReqDTO.Hold("A", "A-1", 1, List.of(), KEY, false)))
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(MerchantErrorCode.UNAVAILABLE);
  }

  private void assertMapped(HttpStatus status, String code, MerchantErrorCode expected) {
    server.reset();
    server
        .expect(requestTo(BASE + "/merchants/A/holds"))
        .andRespond(
            withStatus(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"" + code + "\",\"message\":\"x\"}"));

    assertThatThrownBy(
            () -> client.hold(new MerchantClientReqDTO.Hold("A", "A-1", 1, List.of(), KEY, false)))
        .as("%s %s", status, code)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  private static String hold(String status) {
    return """
    {"holdId":"h1","merchantId":"A","offerId":"A-1","quantity":2,"amount":300000,
     "currency":"KRW","status":"%s","expiresAt":"2026-12-01T00:10:00Z"}
    """
        .formatted(status);
  }

  private static String booking(String status) {
    return """
    {"bookingId":"b1","holdId":"h1","merchantId":"A","status":"%s","amount":300000,
     "refundAmount":%s,"currency":"KRW","updatedAt":"2026-12-01T00:05:00Z"}
    """
        .formatted(status, status.equals("CANCELLED") ? "270000" : "null");
  }
}
