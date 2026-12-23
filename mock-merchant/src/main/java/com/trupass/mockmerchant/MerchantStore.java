package com.trupass.mockmerchant;

import com.trupass.mockmerchant.model.BookingResponse;
import com.trupass.mockmerchant.model.BookingStatus;
import com.trupass.mockmerchant.model.CancellationQuoteResponse;
import com.trupass.mockmerchant.model.Category;
import com.trupass.mockmerchant.model.CreateHoldRequest;
import com.trupass.mockmerchant.model.CreateQuoteRequest;
import com.trupass.mockmerchant.model.HoldResponse;
import com.trupass.mockmerchant.model.HoldStatus;
import com.trupass.mockmerchant.model.Merchant;
import com.trupass.mockmerchant.model.Offer;
import com.trupass.mockmerchant.model.PayHoldRequest;
import com.trupass.mockmerchant.model.QuoteResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 인메모리 판매자 상태. 재시작하면 사라진다. 확정된 예약만은 예약번호에 금액과 확정 시각을 담아, 재시작한 뒤에도 취소할 수 있다(예약 취소는 며칠 뒤에 온다).
 *
 * <p>hold 상태 전이: HELD → (RELEASED | EXPIRED | PAID), PAID → CONFIRMED. 보상 경로 테스트를 위해
 * release·cancel은 같은 대상을 여러 번 불러도 성공한다.
 */
@Component
public class MerchantStore {
  private final Clock clock;
  private final MockMerchantProperties properties;

  private final Map<String, Merchant> merchants =
      toMap(
          List.of(
              new Merchant("A", "Mock Air", Category.FLIGHT),
              new Merchant("B", "Mock Stay", Category.STAY),
              new Merchant("C", "Mock Experience", Category.EXPERIENCE)),
          Merchant::merchantId);

  private final Map<String, Offer> offers =
      toMap(
          List.of(
              new Offer(
                  "A-ICN-KIX-001", "A", Category.FLIGHT, "인천 → 오사카 왕복 (이코노미)", 320_000, "KRW"),
              new Offer(
                  "A-ICN-FUK-001", "A", Category.FLIGHT, "인천 → 후쿠오카 왕복 (이코노미)", 250_000, "KRW"),
              new Offer("B-OSA-HOTEL-001", "B", Category.STAY, "오사카 난바 호텔 2박", 280_000, "KRW"),
              new Offer("B-FUK-HOTEL-001", "B", Category.STAY, "후쿠오카 하카타 호텔 2박", 220_000, "KRW"),
              new Offer(
                  "C-OSA-USJ-001", "C", Category.EXPERIENCE, "유니버설 스튜디오 재팬 1일권", 110_000, "KRW"),
              new Offer(
                  "C-FUK-FOOD-001", "C", Category.EXPERIENCE, "후쿠오카 야타이 푸드 투어", 60_000, "KRW")),
          Offer::offerId);

  /** 견적으로 만든 상품. 고정 상품({@link #offers})과 같은 방식으로 hold를 잡되, 만료 시각이 있다. */
  private final Map<String, QuoteResponse> quotes = new ConcurrentHashMap<>();

  private final Map<String, HoldResponse> holds = new ConcurrentHashMap<>();
  private final Map<String, BookingResponse> bookings = new ConcurrentHashMap<>();

  public MerchantStore(Clock clock, MockMerchantProperties properties) {
    this.clock = clock;
    this.properties = properties;
  }

  public Collection<Merchant> merchants() {
    return merchants.values();
  }

  public List<Offer> offersOf(String merchantId) {
    requireMerchant(merchantId);
    return offers.values().stream().filter(o -> o.merchantId().equals(merchantId)).toList();
  }

  /** 견적을 낸다. 요청 금액 그대로, {@code mock.quote-ttl} 뒤 만료된다. */
  public QuoteResponse createQuote(String merchantId, CreateQuoteRequest request) {
    requireMerchant(merchantId);
    QuoteResponse quote =
        new QuoteResponse(
            "Q-" + merchantId + "-" + UUID.randomUUID(),
            merchantId,
            merchants.get(merchantId).category(),
            request.title(),
            request.amount(),
            request.currency(),
            now().plus(properties.quoteTtl()));
    quotes.put(quote.offerId(), quote);
    return quote;
  }

  public HoldResponse createHold(String merchantId, CreateHoldRequest request) {
    requireMerchant(merchantId);
    Offer offer = offers.get(request.offerId());
    if (offer == null) {
      offer = liveQuote(request.offerId());
    }
    if (offer == null || !offer.merchantId().equals(merchantId)) {
      throw new MockMerchantException(
          HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "offer " + request.offerId() + " not found");
    }
    HoldResponse hold =
        new HoldResponse(
            "hold_" + UUID.randomUUID(),
            merchantId,
            offer.offerId(),
            request.quantity(),
            offer.amount() * request.quantity(),
            offer.currency(),
            HoldStatus.HELD,
            now().plus(properties.holdTtl()));
    holds.put(hold.holdId(), hold);
    return hold;
  }

  public HoldResponse release(String holdId) {
    return transition(
        holdId,
        hold ->
            switch (hold.status()) {
              case HELD, RELEASED, EXPIRED -> hold.withStatus(HoldStatus.RELEASED);
              default -> throw conflict("HOLD_NOT_RELEASABLE", hold);
            });
  }

  public HoldResponse pay(String holdId, PayHoldRequest request) {
    return transition(
        holdId,
        hold ->
            switch (hold.status()) {
              case HELD -> {
                if (request.amount() != hold.amount()
                    || !request.currency().equals(hold.currency())) {
                  throw new MockMerchantException(
                      HttpStatus.UNPROCESSABLE_CONTENT,
                      "AMOUNT_MISMATCH",
                      "expected " + hold.amount() + " " + hold.currency());
                }
                yield hold.withStatus(HoldStatus.PAID);
              }
              case EXPIRED ->
                  throw new MockMerchantException(
                      HttpStatus.GONE, "HOLD_EXPIRED", "hold " + hold.holdId() + " expired");
              default -> throw conflict("HOLD_NOT_PAYABLE", hold);
            });
  }

  public BookingResponse confirm(String holdId) {
    HoldResponse hold =
        transition(
            holdId,
            h -> {
              if (h.status() != HoldStatus.PAID) {
                throw conflict("HOLD_NOT_CONFIRMABLE", h);
              }
              return h.withStatus(HoldStatus.CONFIRMED);
            });
    BookingResponse booking =
        new BookingResponse(
            BookingNo.issue(hold.merchantId(), hold.amount(), hold.currency(), now()),
            hold.holdId(),
            hold.merchantId(),
            BookingStatus.CONFIRMED,
            hold.amount(),
            null,
            hold.currency(),
            now());
    bookings.put(booking.bookingId(), booking);
    return booking;
  }

  /** 지금 취소하면 돌려줄 금액. 이미 취소했으면 409. */
  public CancellationQuoteResponse quoteCancellation(String bookingId) {
    BookingResponse booking = bookings.computeIfAbsent(bookingId, this::restore);
    if (booking == null) {
      throw bookingNotFound(bookingId);
    }
    if (booking.status() == BookingStatus.CANCELLED) {
      throw new MockMerchantException(
          HttpStatus.CONFLICT, "BOOKING_CANCELLED", "booking " + bookingId + " is cancelled");
    }
    long fee = cancelFee(booking);
    return new CancellationQuoteResponse(
        bookingId,
        booking.amount() - fee,
        fee,
        booking.currency(),
        booking.updatedAt().plus(properties.cancelFreeWindow()));
  }

  /** 예약을 취소한다. 이미 취소했으면 그때의 결과를 그대로 돌려준다. */
  public BookingResponse cancelBooking(String bookingId) {
    return bookings.compute(
        bookingId,
        (id, found) -> {
          BookingResponse booking = found == null ? restore(id) : found;
          if (booking == null) {
            throw bookingNotFound(id);
          }
          return booking.status() == BookingStatus.CANCELLED
              ? booking
              : booking.cancelled(booking.amount() - cancelFee(booking), now());
        });
  }

  /** 확정한 뒤 {@code mock.cancel-free-window}까지는 없고, 그 뒤에는 예약 금액의 {@code mock.cancel-fee-percent}%. */
  private long cancelFee(BookingResponse confirmed) {
    boolean free = !now().isAfter(confirmed.updatedAt().plus(properties.cancelFreeWindow()));
    return free ? 0 : confirmed.amount() * properties.cancelFeePercent() / 100;
  }

  /** 재시작 전에 확정한 예약을 예약번호에서 되살린다. 우리가 낸 번호가 아니면 null. */
  private BookingResponse restore(String bookingId) {
    return BookingNo.parse(bookingId)
        .filter(no -> merchants.containsKey(no.merchantId()))
        .map(no ->
            new BookingResponse(
                bookingId,
                null,
                no.merchantId(),
                BookingStatus.CONFIRMED,
                no.amount(),
                null,
                no.currency(),
                no.confirmedAt()))
        .orElse(null);
  }

  private static MockMerchantException bookingNotFound(String bookingId) {
    return new MockMerchantException(
        HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "booking " + bookingId + " not found");
  }

  private HoldResponse transition(String holdId, UnaryOperator<HoldResponse> change) {
    return holds.compute(
        holdId,
        (id, hold) -> {
          if (hold == null) {
            throw new MockMerchantException(
                HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "hold " + id + " not found");
          }
          return change.apply(expireIfNeeded(hold));
        });
  }

  private HoldResponse expireIfNeeded(HoldResponse hold) {
    if (hold.status() == HoldStatus.HELD && !now().isBefore(hold.expiresAt())) {
      return hold.withStatus(HoldStatus.EXPIRED);
    }
    return hold;
  }

  /** 만료되지 않은 견적을 상품으로. 없거나 만료됐으면 null. */
  private Offer liveQuote(String offerId) {
    QuoteResponse quote = quotes.get(offerId);
    if (quote == null || !now().isBefore(quote.expiresAt())) {
      return null;
    }
    return new Offer(
        quote.offerId(),
        quote.merchantId(),
        quote.category(),
        quote.title(),
        quote.amount(),
        quote.currency());
  }

  private void requireMerchant(String merchantId) {
    if (!merchants.containsKey(merchantId)) {
      throw new MockMerchantException(
          HttpStatus.NOT_FOUND, "MERCHANT_NOT_FOUND", "merchant " + merchantId + " not found");
    }
  }

  private static MockMerchantException conflict(String code, HoldResponse hold) {
    return new MockMerchantException(
        HttpStatus.CONFLICT, code, "hold " + hold.holdId() + " is " + hold.status());
  }

  private Instant now() {
    return clock.instant();
  }

  private static <T> Map<String, T> toMap(
      List<T> items, java.util.function.Function<T, String> key) {
    return items.stream().collect(Collectors.toMap(key, t -> t, (a, b) -> a, LinkedHashMap::new));
  }
}
