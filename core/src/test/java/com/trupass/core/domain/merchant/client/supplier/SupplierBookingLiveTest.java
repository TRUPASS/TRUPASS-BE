package com.trupass.core.domain.merchant.client.supplier;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.duffel.DuffelMerchantClient;
import com.trupass.core.domain.merchant.client.liteapi.LiteApiMerchantClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Duffel 테스트 모드와 LiteAPI 샌드박스에 실제로 예약하고 취소하는 수동 테스트. CI에서는 환경 변수가 없어서 건너뛴다. 실제 표 · 방은 나가지 않는다. 실행
 * 방법은 README "실제 판매자 예약"을 본다.
 *
 * <p>순서: 검색 → 견적 → 자리 잡기 → 대금 지급 → 다시 부르기(새로 예약하지 않는다) → 확정 → 취소 견적 → 취소 → 다시 취소(같은 금액).
 *
 * <ul>
 *   <li>{@code DUFFEL_LIVE=1}과 {@code DUFFEL_ACCESS_TOKEN}(duffel_test_)
 *   <li>{@code LITEAPI_LIVE=1}과 {@code LITEAPI_SANDBOX_KEY}(sand_)
 *   <li>{@code TRUPASS_SUPPLIER_CONTACT_EMAIL}, {@code TRUPASS_SUPPLIER_CONTACT_PHONE}
 * </ul>
 */
class SupplierBookingLiveTest {
  private static final List<MerchantClientReqDTO.Traveler> TRAVELERS =
      List.of(
          new MerchantClientReqDTO.Traveler(
              "HONG",
              "GILDONG",
              LocalDate.of(1990, 1, 2),
              TravelerGender.MALE,
              "M12345678",
              LocalDate.now().plusYears(5),
              "KR"));

  private final LocalDate departure = LocalDate.now().plusDays(45);

  @Test
  @EnabledIfEnvironmentVariable(named = "DUFFEL_LIVE", matches = "1")
  void Duffel로_항공을_예약하고_취소한다() {
    String token = System.getenv("DUFFEL_ACCESS_TOKEN");
    RestClient http = restClient("https://api.duffel.com");
    SearchClientResDTO.FlightOffer offer =
        new DuffelFlightSearchClient(http, token)
                .search(
                    new SearchClientReqDTO.Flight(
                        "SEL", "TYO", departure, departure.plusDays(3), 1, null, null, 1, false))
                .stream()
                // 테스트 모드의 가상 항공사 Duffel Airways(ZZ)를 먼저 고른다. 없으면 가장 싼 것.
                .min(
                    Comparator.comparing(
                            (SearchClientResDTO.FlightOffer o) -> !"ZZ".equals(o.ownerCode()))
                        .thenComparing(o -> o.price().amount()))
                .orElseThrow();
    bookAndCancel(
        "duffel-live",
        new DuffelMerchantClient(
            http, http, token, contact(), SupplierBookingLiveTest::krw, Clock.systemUTC()),
        SupplierMerchantClient.FLIGHT,
        new MerchantClientReqDTO.SearchedOffer(offer.source(), offer.offerId()));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "LITEAPI_LIVE", matches = "1")
  void LiteAPI로_숙소를_예약하고_취소한다() {
    String key = System.getenv("LITEAPI_SANDBOX_KEY");
    SearchClientResDTO.StayOffer offer =
        new LiteApiStaySearchClient(restClient("https://api.liteapi.travel/v3.0"), key)
                .search(
                    new SearchClientReqDTO.Stay(
                        "Tokyo", "JP", departure, departure.plusDays(2), 1, null, 20, false))
                .stream()
                .min(
                    Comparator.comparing((SearchClientResDTO.StayOffer o) -> !o.refundable())
                        .thenComparing(o -> o.price().amount()))
                .orElseThrow();
    RestClient booking = restClient("https://book.liteapi.travel/v3.0");
    bookAndCancel(
        "liteapi-live",
        new LiteApiMerchantClient(
            booking, booking, key, contact(), SupplierBookingLiveTest::krw, Clock.systemUTC()),
        SupplierMerchantClient.STAY,
        new MerchantClientReqDTO.SearchedOffer(offer.source(), offer.offerId()));
  }

  private static void bookAndCancel(
      String tag,
      MerchantClient client,
      String merchant,
      MerchantClientReqDTO.SearchedOffer offer) {
    String id = "live_" + UUID.randomUUID().toString().substring(0, 8);
    var quote =
        client.quote(
            new MerchantClientReqDTO.Quote(
                merchant, offer, "수동 확인", Money.krw(1), key(id, merchant, "QUOTE")));
    System.out.printf("[%s] quote: %s expiresAt=%s%n", tag, quote.amount(), quote.expiresAt());

    var hold =
        client.hold(
            new MerchantClientReqDTO.Hold(
                merchant, quote.offerId(), 1, TRAVELERS, key(id, merchant, "HOLD"), false));
    assertThat(hold.amount()).isEqualTo(quote.amount());
    System.out.printf("[%s] hold: reserved=%s%n", tag, !hold.holdId().equals(quote.offerId()));

    client.pay(pay(id, merchant, hold.holdId(), quote.amount(), false));
    client.pay(pay(id, merchant, hold.holdId(), quote.amount(), true));
    System.out.printf("[%s] paid, second call did not book again%n", tag);

    var booking = client.confirm(merchant, hold.holdId(), key(id, merchant, "CONFIRM"));
    System.out.printf(
        "[%s] booked: bookingId=%s reference=%s%n", tag, booking.bookingId(), booking.reference());

    var expected = client.quoteCancellation(merchant, booking.bookingId()).refundAmount();
    var cancelled = client.cancel(merchant, booking.bookingId(), key(id, merchant, "CANCEL"));
    System.out.printf(
        "[%s] cancelled: quoted=%s refunded=%s%n", tag, expected, cancelled.refundedAmount());
    assertThat(cancelled.refundedAmount()).isEqualTo(expected);

    var again = client.cancel(merchant, booking.bookingId(), key(id, merchant, "CANCEL"));
    assertThat(again.refundedAmount()).isEqualTo(cancelled.refundedAmount());
    System.out.printf("[%s] cancelling again returned the same refund%n", tag);
  }

  private static MerchantClientReqDTO.Pay pay(
      String id, String merchant, String holdId, Money amount, boolean again) {
    return new MerchantClientReqDTO.Pay(
        merchant, holdId, amount, TRAVELERS, key(id, merchant, "PAY"), again);
  }

  private static IdempotencyKey key(String id, String merchant, String step) {
    return IdempotencyKey.of(id, merchant, step);
  }

  private static SupplierContact contact() {
    return new SupplierContact(
        System.getenv("TRUPASS_SUPPLIER_CONTACT_EMAIL"),
        System.getenv("TRUPASS_SUPPLIER_CONTACT_PHONE"));
  }

  /** 확인용 고정 환율. */
  private static Money krw(Money money) {
    return Money.KRW.equals(money.currency())
        ? money
        : Money.krw(
            money
                .toDecimal()
                .multiply(new BigDecimal(1400))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact());
  }

  private static RestClient restClient(String baseUrl) {
    var factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    factory.setReadTimeout(Duration.ofSeconds(130));
    return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
  }
}
