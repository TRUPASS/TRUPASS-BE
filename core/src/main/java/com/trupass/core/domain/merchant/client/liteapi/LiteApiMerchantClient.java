package com.trupass.core.domain.merchant.client.liteapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.client.supplier.QuoteToken;
import com.trupass.core.domain.merchant.client.supplier.SupplierContact;
import com.trupass.core.domain.merchant.client.supplier.SupplierErrors;
import com.trupass.core.domain.merchant.client.supplier.SupplierMerchantClient;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * LiteAPI(Nuitee) 숙소 예약(샌드박스). 샌드박스 키({@code sand_})만 받는다.
 *
 * <ul>
 *   <li>견적: {@code prebook}으로 지금 값을 받는다. 방을 잡아 두는지는 문서에 없다.
 *   <li>자리 잡기: 잡는 API가 없어 prebook 값이 그대로인지 다시 본다.
 *   <li>대금 지급: 계정에 등록한 카드({@code ACC_CREDIT_CARD})로 예약한다. 샌드박스에서는 실제로 청구하지 않는다.
 *   <li>취소: 취소 견적 API가 없어 예약의 취소 규정으로 계산한다. 실제 환불액은 취소 응답의 값이다.
 * </ul>
 *
 * <p>우리 예약 번호({@code clientReference})는 prebook 번호로 만든다. 응답을 잃은 예약을 이 번호로 찾는다. 다시 부를 때({@code
 * again})는 새로 예약하지 않고 찾기만 한다.
 */
public final class LiteApiMerchantClient implements MerchantClient {
  private static final Logger log = LoggerFactory.getLogger(LiteApiMerchantClient.class);
  private static final String SANDBOX_KEY_PREFIX = "sand_";
  private static final String REFERENCE_PREFIX = "trupass-";
  private static final String TAG_KRW = "TRUPASS_KRW";
  private static final String CONFIRMED = "CONFIRMED";
  private static final String CANCELLED = "CANCELLED";
  private static final String NON_REFUNDABLE = "NRFN";

  /** 고른 방이 없거나 값이 낡았다(다시 검색해야 한다). */
  private static final Set<Integer> OFFER_GONE = Set.of(2001, 4002, 4004, 4010, 4016, 4040);

  /** 같은 {@code clientReference}로 만든 예약이 이미 있다. */
  private static final int DUPLICATE_REFERENCE = 4005;

  /** 예약이 됐는지 알 수 없는 실패(예약 실패 · 미완료 · 처리 불가). */
  private static final Set<Integer> OUTCOME_UNKNOWN = Set.of(2013, 2014, 5000);

  /** 상대가 예약을 고치는 중이라 취소하지 못했다. 잠시 뒤 다시 부르면 된다. */
  private static final int BUSY = 40906;

  private final RestClient reads;
  private final RestClient writes;
  private final SupplierContact contact;
  private final UnaryOperator<Money> toKrw;
  private final Clock clock;

  /**
   * @param reads 조회 · 견적에 쓴다
   * @param writes 예약 · 취소에 쓴다. 호텔 응답을 기다려 오래 걸린다
   */
  public LiteApiMerchantClient(
      RestClient reads,
      RestClient writes,
      String apiKey,
      SupplierContact contact,
      UnaryOperator<Money> toKrw,
      Clock clock) {
    if (apiKey == null || !apiKey.startsWith(SANDBOX_KEY_PREFIX)) {
      throw new IllegalStateException(
          "trupass.search.liteapi.api-key must be a sandbox key (sand_…)");
    }
    this.reads = reads.mutate().defaultHeader("X-API-Key", apiKey).build();
    this.writes = writes.mutate().defaultHeader("X-API-Key", apiKey).build();
    this.contact = contact;
    this.toKrw = toKrw;
    this.clock = clock;
  }

  @Override
  public String merchantFor(OfferCategory category) {
    return SupplierMerchantClient.STAY;
  }

  @Override
  public List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request) {
    return List.of();
  }

  // ---------------------------------------------------------------- 견적 · 자리 잡기

  @Override
  public MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request) {
    if (!LiteApiStaySearchClient.SOURCE.equals(request.offer().source())) {
      throw new GeneralException(MerchantErrorCode.NOT_BOOKABLE);
    }
    Prebook prebook;
    try {
      prebook =
          call(
              "prebook",
              () ->
                  reads
                      .post()
                      .uri("/rates/prebook")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .body(new PrebookRequest(request.offer().offerId(), false))
                      .retrieve()
                      .body(PrebookEnvelope.class));
    } catch (LiteApiException e) {
      throw e.offerFailure();
    }
    Money price = prebook.toPrice();
    Money krw = toKrw.apply(price);
    return new MerchantClientResDTO.Quote(
        new QuoteToken(prebook.prebookId(), price, krw.amount()).encode(),
        request.merchantId(),
        OfferCategory.STAY,
        request.title(),
        krw,
        null);
  }

  @Override
  public MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request) {
    QuoteToken quoted = QuoteToken.parse(request.offerId());
    // 아무것도 만들지 않으므로 다시 불러도 같다.
    Prebook prebook = SupplierErrors.beforeSending(() -> prebook(quoted.id()));
    return new MerchantClientResDTO.Hold(
        request.offerId(),
        request.merchantId(),
        request.offerId(),
        quoted.krwOf(prebook.toPrice(), toKrw),
        null);
  }

  /** 잡아 둔 것이 없어 할 일이 없다. */
  @Override
  public void release(String merchantId, String holdId, IdempotencyKey idempotencyKey) {}

  private Prebook prebook(String prebookId) {
    try {
      return call(
          "prebook lookup",
          () ->
              reads
                  .get()
                  .uri("/prebooks/{id}", prebookId)
                  .accept(MediaType.APPLICATION_JSON)
                  .retrieve()
                  .body(PrebookEnvelope.class));
    } catch (LiteApiException e) {
      throw e.offerFailure();
    }
  }

  // ---------------------------------------------------------------- 대금 지급 · 확정

  @Override
  public MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request) {
    QuoteToken quoted = QuoteToken.parse(request.holdId());
    String reference = REFERENCE_PREFIX + quoted.id();
    if (request.again()) {
      Booking made = findBooking(reference);
      if (made == null) {
        throw new GeneralException(MerchantErrorCode.TIMEOUT);
      }
      return new MerchantClientResDTO.Payment(made.bookingId(), request.amount(), clock.instant());
    }
    try {
      Booking booked =
          call(
              "book",
              () ->
                  writes
                      .post()
                      .uri("/rates/book")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .body(bookRequest(quoted, reference, request))
                      .retrieve()
                      .body(BookingEnvelope.class));
      return new MerchantClientResDTO.Payment(
          booked.bookingId(), request.amount(), clock.instant());
    } catch (LiteApiException e) {
      if (e.code == DUPLICATE_REFERENCE) {
        // 이미 예약돼 있다. 확정 단계가 이 번호로 찾는다.
        return new MerchantClientResDTO.Payment(reference, request.amount(), clock.instant());
      }
      throw e.rejectedOrUnknown();
    }
  }

  private BookRequest bookRequest(
      QuoteToken quoted, String reference, MerchantClientReqDTO.Pay request) {
    if (request.travelers().isEmpty()) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    MerchantClientReqDTO.Traveler first = request.travelers().getFirst();
    return new BookRequest(
        quoted.id(),
        reference,
        new Holder(first.givenName(), first.familyName(), contact.email(), contact.phone()),
        // 검색할 때 방 하나에 모두 묵는 조건으로 찾는다.
        request.travelers().stream()
            .map(t -> new Guest(1, t.givenName(), t.familyName(), contact.email()))
            .toList(),
        new PaymentMethod("ACC_CREDIT_CARD"),
        Map.of(TAG_KRW, String.valueOf(quoted.krw())));
  }

  @Override
  public MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    Booking booking = findBooking(REFERENCE_PREFIX + QuoteToken.parse(holdId).id());
    if (booking == null || !CONFIRMED.equals(booking.status())) {
      // 대금을 보낸 뒤에만 부른다. 예약이 없거나 확정이 아니면 돈이 어떻게 됐는지 모르는 것이라, 거절로 답하지 않는다(거절은 "대금이 가지 않았다"로 읽힌다).
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    String code = booking.hotelConfirmationCode();
    return new MerchantClientResDTO.Booking(
        booking.bookingId(),
        code == null || code.isBlank() || code.length() > 64 ? null : code,
        holdId,
        merchantId,
        clock.instant());
  }

  /** 우리 예약 번호로 찾은 예약. */
  private @Nullable Booking findBooking(String reference) {
    BookingsEnvelope found;
    try {
      found =
          send(
              "booking lookup",
              () ->
                  reads
                      .get()
                      .uri(uri ->
                          uri.path("/bookings")
                              .queryParam("clientReference", "{reference}")
                              .build(reference))
                      .accept(MediaType.APPLICATION_JSON)
                      .retrieve()
                      .body(BookingsEnvelope.class));
      if (found.error() != null) {
        throw new LiteApiException(200, found.error());
      }
    } catch (LiteApiException e) {
      // 찾지 못한 것이지 없는 것이 아니다.
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return found.data() == null
        ? null
        : found.data().stream()
            .filter(b -> reference.equals(b.clientReference()) && b.bookingId() != null)
            .findFirst()
            .orElse(null);
  }

  // ---------------------------------------------------------------- 취소

  @Override
  public MerchantClientResDTO.CancellationQuote quoteCancellation(
      String merchantId, String bookingId) {
    Booking booking = booking(bookingId);
    if (!CONFIRMED.equals(booking.status())) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    return new MerchantClientResDTO.CancellationQuote(bookingId, expectedRefund(booking));
  }

  /** 지금 취소하면 돌려받을 금액. 읽지 못하는 규정은 위약금이 이미 붙은 것으로 본다(적게 안내하는 쪽). */
  private Money expectedRefund(Booking booking) {
    CancellationPolicies policies = booking.cancellationPolicies();
    if (policies == null || NON_REFUNDABLE.equals(policies.refundableTag())) {
      return Money.krw(0);
    }
    Instant now = clock.instant();
    Money paid = booking.toPrice();
    long fee = 0;
    for (CancelPolicyInfo info :
        policies.cancelPolicyInfos() == null
            ? List.<CancelPolicyInfo>of()
            : policies.cancelPolicyInfos()) {
      Instant from = feeFrom(info);
      if (from != null && from.isAfter(now)) {
        continue;
      }
      if (info.amount() == null || !(info.type() == null || "amount".equals(info.type()))) {
        return Money.krw(0);
      }
      Money policyFee = money(info.amount(), info.currency(), RoundingMode.UP);
      fee = Math.max(fee, krw(booking, paid, policyFee).amount());
    }
    long paidKrw = krw(booking, paid, paid).amount();
    return Money.krw(Math.max(0, paidKrw - fee));
  }

  /** 이 위약금이 붙기 시작하는 시각. 시간대는 언제나 GMT다. 읽지 못하면 {@code null}. */
  private static @Nullable Instant feeFrom(CancelPolicyInfo info) {
    String at = info.cancelTime() == null ? "" : info.cancelTime().strip().replace(' ', 'T');
    try {
      if (at.length() == 10) {
        return LocalDate.parse(at).atStartOfDay().toInstant(ZoneOffset.UTC);
      }
      return at.length() > 19 && (at.endsWith("Z") || at.lastIndexOf('+') > 10)
          ? OffsetDateTime.parse(at).toInstant()
          : LocalDateTime.parse(at).toInstant(ZoneOffset.UTC);
    } catch (DateTimeException e) {
      return null;
    }
  }

  @Override
  public MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey) {
    Booking booking = booking(bookingId);
    if (booking.cancelled()) {
      return alreadyCancelled(booking);
    }
    if (!CONFIRMED.equals(booking.status())) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    Cancelled done;
    try {
      done =
          call(
              "cancel",
              () ->
                  writes
                      .put()
                      .uri("/bookings/{id}", bookingId)
                      .accept(MediaType.APPLICATION_JSON)
                      .retrieve()
                      .body(CancelledEnvelope.class));
    } catch (LiteApiException e) {
      if (e.code == BUSY) {
        throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
      }
      throw e.rejectedOrUnknown();
    }
    if (done.status() == null
        || !done.status().startsWith(CANCELLED)
        || done.refundAmount() == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    Money refund = money(done.refundAmount(), done.currency(), RoundingMode.DOWN);
    return new MerchantClientResDTO.Cancellation(
        bookingId, krw(booking, booking.toPrice(), refund), clock.instant());
  }

  /** 앞선 취소의 응답을 잃었다. 예약에 적힌 환불액을 쓴다. 환불액이 분명하지 않으면 모르는 결과로 남긴다. */
  private MerchantClientResDTO.Cancellation alreadyCancelled(Booking booking) {
    BigDecimal refunded = booking.amountRefunded();
    if (refunded == null || refunded.signum() == 0 && CANCELLED.equals(booking.status())) {
      log.warn(
          "liteapi booking is cancelled but the refund is unclear: booking={}",
          booking.bookingId());
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    Money refund = money(refunded, booking.currency(), RoundingMode.DOWN);
    return new MerchantClientResDTO.Cancellation(
        booking.bookingId(), krw(booking, booking.toPrice(), refund), clock.instant());
  }

  private Booking booking(String bookingId) {
    try {
      return call(
          "booking",
          () ->
              reads
                  .get()
                  .uri("/bookings/{id}", bookingId)
                  .accept(MediaType.APPLICATION_JSON)
                  .retrieve()
                  .body(BookingEnvelope.class));
    } catch (LiteApiException e) {
      throw e.rejectedOrUnknown();
    }
  }

  /** 예약 통화 금액의 원화 값. 예약할 때 적어 둔 원화 금액이 있으면 그 비율로 바꾼다. */
  private Money krw(Booking booking, Money paid, Money part) {
    String krw = booking.customTags() == null ? null : booking.customTags().get(TAG_KRW);
    return krw == null || !krw.matches("\\d{1,15}") || !paid.currency().equals(part.currency())
        ? toKrw.apply(part)
        : QuoteToken.prorate(Long.parseLong(krw), part, paid);
  }

  // ---------------------------------------------------------------- 호출

  /** 부르고 {@code data}를 꺼낸다. LiteAPI는 200으로도 오류를 줄 수 있다. */
  private static <T> T call(String what, Supplier<? extends Envelope<T>> request) {
    Envelope<T> response = send(what, request);
    if (response.error() != null) {
      log.warn("liteapi {} failed: status=200 code={}", what, response.error().code());
      throw new LiteApiException(200, response.error());
    }
    if (response.data() == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return response.data();
  }

  /** 응답 본문에는 투숙객 정보가 섞일 수 있어, 상태 · 오류 코드만 남긴다. */
  private static <T> T send(String what, Supplier<T> request) {
    T response;
    try {
      response = request.get();
    } catch (RestClientResponseException e) {
      LiteApiException failure = LiteApiException.of(e);
      log.warn("liteapi {} failed: status={} code={}", what, failure.status, failure.code);
      throw failure;
    } catch (RestClientException e) {
      MerchantErrorCode code = SupplierErrors.noAnswer(e);
      log.warn("liteapi {} got no answer: {}", what, code);
      throw new GeneralException(code);
    }
    if (response == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return response;
  }

  /** 소수가 통화 자릿수보다 길면 {@code rounding}으로 맞춘다. {@code UNNECESSARY}면 맞추지 않고 실패한다. */
  private static Money money(BigDecimal amount, String currency, RoundingMode rounding) {
    try {
      int digits = Currency.getInstance(currency).getDefaultFractionDigits();
      return Money.fromDecimal(amount.setScale(digits, rounding), currency);
    } catch (ArithmeticException | IllegalArgumentException | NullPointerException e) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
  }

  /** LiteAPI가 오류로 답했다. 이 클래스 밖으로는 {@link GeneralException}으로 바꿔 나간다. */
  private static final class LiteApiException extends RuntimeException {
    private final int status;
    private final int code;

    private LiteApiException(int status, @Nullable ApiError error) {
      super("liteapi error " + status, null, false, false);
      this.status = status;
      this.code = error == null || error.code() == null ? 0 : error.code();
    }

    static LiteApiException of(RestClientResponseException e) {
      ApiError error = null;
      try {
        ErrorEnvelope body = e.getResponseBodyAs(ErrorEnvelope.class);
        error = body == null ? null : body.error();
      } catch (RuntimeException ignored) {
        // 오류 본문을 읽지 못하면 상태 코드만으로 나눈다.
      }
      return new LiteApiException(e.getStatusCode().value(), error);
    }

    GeneralException offerFailure() {
      return OFFER_GONE.contains(code)
          ? new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND)
          : rejectedOrUnknown();
    }

    /** 됐는지 모르는 코드이거나 코드 없는 5xx면 모르는 실패, 나머지는 거절. */
    GeneralException rejectedOrUnknown() {
      boolean unknown =
          OUTCOME_UNKNOWN.contains(code) || status >= 500 || code == 0 && status < 400;
      return new GeneralException(
          unknown ? MerchantErrorCode.UNAVAILABLE : MerchantErrorCode.REJECTED);
    }
  }

  // ---- LiteAPI 요청 형식 ----

  record PrebookRequest(String offerId, boolean usePaymentSdk) {}

  record BookRequest(
      String prebookId,
      String clientReference,
      Holder holder,
      List<Guest> guests,
      PaymentMethod payment,
      Map<String, String> customTags) {}

  record Holder(String firstName, String lastName, String email, String phone) {}

  record Guest(int occupancyNumber, String firstName, String lastName, String email) {}

  record PaymentMethod(String method) {}

  // ---- LiteAPI 응답 형식(필요한 필드만) ----

  interface Envelope<T> {
    @Nullable T data();

    @Nullable ApiError error();
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ApiError(Integer code) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorEnvelope(ApiError error) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record PrebookEnvelope(Prebook data, ApiError error) implements Envelope<Prebook> {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Prebook(String prebookId, BigDecimal price, String currency) {
    Money toPrice() {
      return money(price, currency, RoundingMode.UNNECESSARY);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record BookingEnvelope(Booking data, ApiError error) implements Envelope<Booking> {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record BookingsEnvelope(List<Booking> data, ApiError error) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Booking(
      String bookingId,
      String clientReference,
      String status,
      String hotelConfirmationCode,
      BigDecimal price,
      String currency,
      BigDecimal amountRefunded,
      CancellationPolicies cancellationPolicies,
      Map<String, String> customTags) {
    Money toPrice() {
      return money(price, currency, RoundingMode.UNNECESSARY);
    }

    boolean cancelled() {
      return status != null && status.startsWith(CANCELLED);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record CancellationPolicies(String refundableTag, List<CancelPolicyInfo> cancelPolicyInfos) {}

  /** 이 시각부터 취소하면 {@code amount}를 위약금으로 낸다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record CancelPolicyInfo(String cancelTime, BigDecimal amount, String type, String currency) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record CancelledEnvelope(Cancelled data, ApiError error) implements Envelope<Cancelled> {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Cancelled(
      String status, @JsonProperty("refund_amount") BigDecimal refundAmount, String currency) {}
}
