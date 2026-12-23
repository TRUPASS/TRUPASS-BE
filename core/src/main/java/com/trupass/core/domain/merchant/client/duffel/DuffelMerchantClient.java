package com.trupass.core.domain.merchant.client.duffel;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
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
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Duffel 항공 예약(테스트 모드). 테스트 토큰({@code duffel_test_})만 받는다.
 *
 * <ul>
 *   <li>견적: 고른 offer를 다시 읽어 지금 값을 받는다. 검색 결과의 offer는 15~30분이면 만료되어, 그 뒤에는 다시 검색해야 한다.
 *   <li>자리 잡기: 나중에 결제할 수 있는 offer면 결제 없는 주문({@code type = hold})을 만든다. 바로 결제해야 하는 offer는 자리를 잡을 수
 *       없어 값만 다시 확인한다.
 *   <li>대금 지급: 잡아 둔 주문을 Duffel 잔액으로 결제한다. 자리를 못 잡은 offer는 이때 결제와 함께 주문을 만든다({@code type =
 *       instant}).
 *   <li>취소: 취소 견적을 만들고 확정한다. 돈이 아닌 것(항공사 크레딧 · 바우처)으로 돌려주는 표는 취소하지 않고 거절한다.
 * </ul>
 *
 * <p>Duffel은 멱등키를 받지 않고, 응답을 잃은 주문 · 결제를 다시 보내지 말라고 한다. 그래서 다시 부를 때({@code again})는 새로 만들지 않고 offer
 * 번호로 주문을 찾기만 한다. 못 찾으면 결과를 모르는 실패로 남긴다.
 *
 * <p>금액은 원화로 주고받는다. 결제한 원화 금액을 주문의 {@code metadata}에 적어 두고, 환불도 같은 비율로 바꾼다.
 */
public final class DuffelMerchantClient implements MerchantClient {
  private static final Logger log = LoggerFactory.getLogger(DuffelMerchantClient.class);
  private static final String TEST_TOKEN_PREFIX = "duffel_test_";
  private static final String META_KRW = "trupass_krw";
  private static final String META_PRICE = "trupass_price";
  private static final String META_KEY = "trupass_key";

  /** 돈으로 돌아오는 환불. */
  private static final Set<String> CASH_REFUND = Set.of("balance", "original_form_of_payment");

  /** 그 상품은 이제 살 수 없다(다시 검색해야 한다). */
  private static final Set<String> OFFER_GONE =
      Set.of(
          "offer_expired",
          "price_changed",
          "not_found",
          "offer_request_already_booked",
          "order_creation_already_attempted");

  private final RestClient reads;
  private final RestClient writes;
  private final SupplierContact contact;
  private final UnaryOperator<Money> toKrw;
  private final Clock clock;

  /**
   * @param reads 조회 · 취소 견적에 쓴다
   * @param writes 예약 · 결제 · 취소 확정에 쓴다. 항공사 응답을 기다려 오래 걸린다(Duffel은 130초 이상을 권한다)
   */
  public DuffelMerchantClient(
      RestClient reads,
      RestClient writes,
      String accessToken,
      SupplierContact contact,
      UnaryOperator<Money> toKrw,
      Clock clock) {
    if (accessToken == null || !accessToken.startsWith(TEST_TOKEN_PREFIX)) {
      throw new IllegalStateException(
          "trupass.search.duffel.access-token must be a test-mode token (duffel_test_…)");
    }
    this.reads = authorized(reads, accessToken);
    this.writes = authorized(writes, accessToken);
    this.contact = contact;
    this.toKrw = toKrw;
    this.clock = clock;
  }

  private static RestClient authorized(RestClient restClient, String accessToken) {
    return restClient
        .mutate()
        .defaultHeader("Authorization", "Bearer " + accessToken)
        .defaultHeader("Duffel-Version", "v2")
        .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
        .build();
  }

  @Override
  public String merchantFor(OfferCategory category) {
    return SupplierMerchantClient.FLIGHT;
  }

  @Override
  public List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request) {
    return List.of();
  }

  // ---------------------------------------------------------------- 견적 · 자리 잡기

  @Override
  public MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request) {
    if (!DuffelFlightSearchClient.SOURCE.equals(request.offer().source())) {
      throw new GeneralException(MerchantErrorCode.NOT_BOOKABLE);
    }
    Offer offer = offer(request.offer().offerId());
    Instant expiresAt = offer.expiresAt() == null ? null : Instant.parse(offer.expiresAt());
    if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
      throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
    }
    Money price = offer.price();
    Money krw = toKrw.apply(price);
    return new MerchantClientResDTO.Quote(
        new QuoteToken(offer.id(), price, krw.amount()).encode(),
        request.merchantId(),
        OfferCategory.FLIGHT,
        request.title(),
        krw,
        expiresAt);
  }

  @Override
  public MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request) {
    QuoteToken quoted = QuoteToken.parse(request.offerId());
    if (request.again()) {
      Order made = findOrder(quoted.id());
      if (made != null) {
        return held(request, quoted, made);
      }
    }
    Offer offer = SupplierErrors.beforeSending(() -> offer(quoted.id()));
    Money krw = quoted.krwOf(offer.price(), toKrw);
    if (offer.requiresInstantPayment() || krw.amount() > quoted.krw()) {
      // 잡을 수 없는 표이거나 값이 올랐다. 값이 올랐으면 부르는 쪽이 멈춘다.
      return new MerchantClientResDTO.Hold(
          request.offerId(),
          request.merchantId(),
          request.offerId(),
          krw,
          offer.expiresAt() == null ? null : Instant.parse(offer.expiresAt()));
    }
    if (request.again()) {
      throw new GeneralException(MerchantErrorCode.TIMEOUT);
    }
    return held(
        request,
        quoted,
        create("hold", offer, quoted, request.travelers(), null, request.idempotencyKey()));
  }

  private MerchantClientResDTO.Hold held(
      MerchantClientReqDTO.Hold request, QuoteToken quoted, Order order) {
    PaymentStatus status = order.paymentStatus();
    return new MerchantClientResDTO.Hold(
        order.id(),
        request.merchantId(),
        request.offerId(),
        quoted.krwOf(order.price(), toKrw),
        status == null || status.paymentRequiredBy() == null
            ? null
            : Instant.parse(status.paymentRequiredBy()));
  }

  /** 결제하지 않은 주문을 취소한다. 자리를 잡지 않은 견적이면 할 일이 없다. */
  @Override
  public void release(String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    if (QuoteToken.matches(holdId)) {
      return;
    }
    Order order = order(holdId);
    if (order.cancelledAt() != null) {
      return;
    }
    if (!order.awaitingPayment()) {
      // 결제한 주문이다. 자리 해제로 다루면 환불을 놓친다.
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    confirmCancellation(createCancellation(holdId));
  }

  // ---------------------------------------------------------------- 대금 지급 · 확정

  @Override
  public MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request) {
    String orderId = QuoteToken.matches(request.holdId()) ? payAndBook(request) : payHeld(request);
    return new MerchantClientResDTO.Payment(orderId, request.amount(), clock.instant());
  }

  private String payAndBook(MerchantClientReqDTO.Pay request) {
    QuoteToken quoted = QuoteToken.parse(request.holdId());
    if (request.again()) {
      Order made = findOrder(quoted.id());
      if (made == null) {
        throw new GeneralException(MerchantErrorCode.TIMEOUT);
      }
      return made.id();
    }
    Offer offer = SupplierErrors.beforeSending(() -> offer(quoted.id()));
    Money price = offer.price();
    if (quoted.krwOf(price, toKrw).amount() > quoted.krw()) {
      throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
    }
    return create(
            "instant",
            offer,
            quoted,
            request.travelers(),
            List.of(PaymentRequest.balance(price)),
            request.idempotencyKey())
        .id();
  }

  private String payHeld(MerchantClientReqDTO.Pay request) {
    Order order =
        request.again()
            ? order(request.holdId())
            : SupplierErrors.beforeSending(() -> order(request.holdId()));
    if (order.cancelledAt() != null) {
      throw new GeneralException(MerchantErrorCode.HOLD_EXPIRED);
    }
    if (!order.awaitingPayment()) {
      return order.id();
    }
    if (request.again()) {
      throw new GeneralException(MerchantErrorCode.TIMEOUT);
    }
    Money price = order.price();
    String agreed = order.meta(META_PRICE);
    if (agreed != null && !agreed.equals(price.currency() + " " + price.amount())) {
      log.warn("duffel order price changed before payment: order={}", order.id());
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    Payment payment;
    try {
      PaymentEnvelope envelope =
          call(
              "payment",
              () ->
                  writes
                      .post()
                      .uri("/air/payments")
                      .contentType(MediaType.APPLICATION_JSON)
                      .body(
                          new PaymentBody(
                              new PaymentData(order.id(), PaymentRequest.balance(price))))
                      .retrieve()
                      .body(PaymentEnvelope.class));
      payment = envelope.data();
    } catch (DuffelException e) {
      if ("already_paid".equals(e.code)) {
        return order.id();
      }
      if ("past_payment_required_by_date".equals(e.code) || "already_cancelled".equals(e.code)) {
        throw new GeneralException(MerchantErrorCode.HOLD_EXPIRED);
      }
      throw e.rejectedOrUnknown();
    }
    String status = payment == null ? null : payment.status();
    if ("failed".equals(status) || "cancelled".equals(status)) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    if (!"succeeded".equals(status)) {
      throw new GeneralException(MerchantErrorCode.TIMEOUT);
    }
    return order.id();
  }

  @Override
  public MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    Order order =
        QuoteToken.matches(holdId) ? findOrder(QuoteToken.parse(holdId).id()) : order(holdId);
    if (order == null || order.awaitingPayment() || order.cancelledAt() != null) {
      // 대금을 보낸 뒤에만 부른다. 주문이 없거나 결제 전이거나 취소돼 있으면 돈이 어떻게 됐는지 모르는 것이라, 거절로 답하지 않는다(거절은 "대금이 가지
      // 않았다"로 읽힌다). 사람이 확인해야 한다.
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return new MerchantClientResDTO.Booking(
        order.id(), order.bookingReference(), holdId, merchantId, clock.instant());
  }

  // ---------------------------------------------------------------- 취소

  /** 취소 견적을 만든다. 확정하지 않으면 예약은 그대로다. */
  @Override
  public MerchantClientResDTO.CancellationQuote quoteCancellation(
      String merchantId, String bookingId) {
    Order order = order(bookingId);
    if (order.cancelledAt() != null) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    return new MerchantClientResDTO.CancellationQuote(
        bookingId, refund(order, createCancellation(bookingId)));
  }

  @Override
  public MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey) {
    Order order = order(bookingId);
    if (order.cancelledAt() != null) {
      return cancelled(order, order.cancellation());
    }
    Cancellation pending;
    try {
      pending = createCancellation(bookingId);
    } catch (AlreadyCancelledException e) {
      Order again = order(bookingId);
      if (again.cancelledAt() == null) {
        throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
      }
      return cancelled(again, again.cancellation());
    }
    // 돈으로 돌아오지 않는 취소면 확정하기 전에 멈춘다.
    refund(order, pending);
    return cancelled(order, confirmCancellation(pending));
  }

  /** 이미 취소된 주문의 결과. 돌려받은 돈을 알 수 없으면 거절이 아니라 모르는 결과로 남긴다(예약은 이미 없다). */
  private MerchantClientResDTO.Cancellation cancelled(Order order, @Nullable Cancellation done) {
    Money refunded;
    try {
      refunded = done == null ? null : refund(order, done);
    } catch (GeneralException e) {
      refunded = null;
    }
    if (refunded == null) {
      log.warn("duffel order is cancelled but the refund is unclear: order={}", order.id());
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return new MerchantClientResDTO.Cancellation(
        order.id(),
        refunded,
        done.confirmedAt() == null ? clock.instant() : Instant.parse(done.confirmedAt()));
  }

  /** 돌려받을 원화 금액. 결제할 때의 원화 금액에 공급사 환불 비율을 곱한다. */
  private Money refund(Order order, Cancellation cancellation) {
    if (cancellation.refundAmount() == null || cancellation.refundCurrency() == null) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    Money refund = money(cancellation.refundAmount(), cancellation.refundCurrency());
    if (refund.amount() == 0) {
      return Money.krw(0);
    }
    if (!CASH_REFUND.contains(cancellation.refundTo())) {
      log.warn(
          "duffel refund is not cash: order={} refund_to={}", order.id(), cancellation.refundTo());
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    Money total = order.price();
    String krw = order.meta(META_KRW);
    return krw == null || !total.currency().equals(refund.currency())
        ? toKrw.apply(refund)
        : QuoteToken.prorate(Long.parseLong(krw), refund, total);
  }

  private Cancellation createCancellation(String orderId) {
    try {
      return required(
          call(
                  "cancellation",
                  () ->
                      reads
                          .post()
                          .uri("/air/order_cancellations")
                          .contentType(MediaType.APPLICATION_JSON)
                          .body(Map.of("data", Map.of("order_id", orderId)))
                          .retrieve()
                          .body(CancellationEnvelope.class))
              .data());
    } catch (DuffelException e) {
      if ("already_cancelled".equals(e.code)) {
        throw new AlreadyCancelledException();
      }
      throw e.rejectedOrUnknown();
    }
  }

  private Cancellation confirmCancellation(Cancellation pending) {
    Cancellation done;
    try {
      done =
          required(
              call(
                      "cancellation confirm",
                      () ->
                          writes
                              .post()
                              .uri("/air/order_cancellations/{id}/actions/confirm", pending.id())
                              .retrieve()
                              .body(CancellationEnvelope.class))
                  .data());
    } catch (DuffelException e) {
      if ("expired_confirmation".equals(e.code) || "already_cancelled".equals(e.code)) {
        // 다시 부르면 주문을 새로 읽어 이미 취소됐는지 본다.
        throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
      }
      throw e.rejectedOrUnknown();
    }
    if (done.confirmedAt() == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return done;
  }

  // ---------------------------------------------------------------- 읽기 · 주문 만들기

  private Offer offer(String offerId) {
    try {
      Offer offer =
          required(
              call(
                      "offer",
                      () ->
                          reads
                              .get()
                              .uri("/air/offers/{id}", offerId)
                              .retrieve()
                              .body(OfferEnvelope.class))
                  .data());
      if (offer.totalAmount() == null || offer.passengers() == null) {
        throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
      }
      return offer;
    } catch (DuffelException e) {
      if (e.status == HttpStatus.NOT_FOUND.value()
          || e.status == HttpStatus.UNPROCESSABLE_CONTENT.value()) {
        throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
      }
      throw e.rejectedOrUnknown();
    }
  }

  private Order order(String orderId) {
    try {
      return required(
          call(
                  "order",
                  () ->
                      reads
                          .get()
                          .uri("/air/orders/{id}", orderId)
                          .retrieve()
                          .body(OrderEnvelope.class))
              .data());
    } catch (DuffelException e) {
      throw e.rejectedOrUnknown();
    }
  }

  /** 이 offer로 만든 주문. offer 하나로는 주문을 하나만 만들 수 있다. */
  private @Nullable Order findOrder(String offerId) {
    try {
      List<Order> found =
          call(
                  "order lookup",
                  () ->
                      reads
                          .get()
                          .uri(uri ->
                              uri.path("/air/orders").queryParam("offer_id", offerId).build())
                          .retrieve()
                          .body(OrdersEnvelope.class))
              .data();
      return found == null || found.isEmpty() ? null : found.getFirst();
    } catch (DuffelException e) {
      // 찾지 못한 것이지 없는 것이 아니다.
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
  }

  private Order create(
      String type,
      Offer offer,
      QuoteToken quoted,
      List<MerchantClientReqDTO.Traveler> travelers,
      @Nullable List<PaymentRequest> payments,
      IdempotencyKey key) {
    Money price = offer.price();
    OrderRequest body =
        new OrderRequest(
            type,
            List.of(offer.id()),
            passengers(offer, travelers),
            payments,
            Map.of(
                META_KEY,
                key.value(),
                META_KRW,
                String.valueOf(quoted.krwOf(price, toKrw).amount()),
                META_PRICE,
                price.currency() + " " + price.amount()));
    OrderEnvelope created;
    try {
      created =
          call(
              "order create",
              () ->
                  writes
                      .post()
                      .uri("/air/orders")
                      .contentType(MediaType.APPLICATION_JSON)
                      .body(new OrderBody(body))
                      .retrieve()
                      .body(OrderEnvelope.class));
    } catch (DuffelException e) {
      if ("offer_no_longer_available".equals(e.code)) {
        throw new GeneralException(MerchantErrorCode.SOLD_OUT);
      }
      if (OFFER_GONE.contains(e.code)) {
        throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
      }
      if (e.status == HttpStatus.SERVICE_UNAVAILABLE.value()) {
        // 예약이 만들어지지 않은 것이 확실한 응답이다.
        throw new GeneralException(MerchantErrorCode.REJECTED);
      }
      throw e.rejectedOrUnknown();
    }
    if (created.data() == null || created.data().id() == null) {
      // 202: 받았지만 아직 결과가 없다. 다시 보내면 두 번 예약될 수 있다.
      throw new GeneralException(MerchantErrorCode.TIMEOUT);
    }
    return created.data();
  }

  private List<PassengerRequest> passengers(
      Offer offer, List<MerchantClientReqDTO.Traveler> travelers) {
    if (offer.passengers().size() != travelers.size()) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    boolean passportAccepted =
        offer.identityDocumentTypes() != null && offer.identityDocumentTypes().contains("passport");
    List<PassengerRequest> result = new ArrayList<>();
    for (int i = 0; i < travelers.size(); i++) {
      MerchantClientReqDTO.Traveler t = travelers.get(i);
      boolean hasPassport =
          t.passportNumber() != null
              && t.passportIssuingCountry() != null
              && t.passportExpiresOn() != null;
      if (Boolean.TRUE.equals(offer.identityDocumentsRequired()) && !hasPassport) {
        throw new GeneralException(MerchantErrorCode.REJECTED);
      }
      boolean female = t.gender() == TravelerGender.FEMALE;
      result.add(
          new PassengerRequest(
              offer.passengers().get(i).id(),
              female ? "ms" : "mr",
              female ? "f" : "m",
              t.givenName(),
              t.familyName(),
              t.birthDate(),
              contact.email(),
              contact.phone(),
              passportAccepted && hasPassport
                  ? List.of(
                      new IdentityDocument(
                          "passport",
                          t.passportNumber(),
                          t.passportIssuingCountry(),
                          t.passportExpiresOn()))
                  : null));
    }
    return result;
  }

  // ---------------------------------------------------------------- 호출

  /** 응답 본문에는 여행자 정보가 섞일 수 있어, 상태 · 오류 코드 · 요청 번호만 남긴다. */
  private static <T> T call(String what, Supplier<T> request) {
    T response;
    try {
      response = request.get();
    } catch (RestClientResponseException e) {
      DuffelException failure = DuffelException.of(e);
      log.warn(
          "duffel {} failed: status={} code={} request={}",
          what,
          failure.status,
          failure.code,
          failure.requestId);
      throw failure;
    } catch (RestClientException e) {
      MerchantErrorCode code = SupplierErrors.noAnswer(e);
      log.warn("duffel {} got no answer: {}", what, code);
      throw new GeneralException(code);
    }
    if (response == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return response;
  }

  private static <T> T required(@Nullable T data) {
    if (data == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return data;
  }

  private static Money money(String amount, String currency) {
    try {
      return Money.fromDecimal(new BigDecimal(amount), currency);
    } catch (ArithmeticException | IllegalArgumentException e) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
  }

  private static final class AlreadyCancelledException extends GeneralException {
    AlreadyCancelledException() {
      super(MerchantErrorCode.REJECTED);
    }
  }

  /** Duffel이 오류로 답했다. 이 클래스 밖으로는 {@link GeneralException}으로 바꿔 나간다. */
  private static final class DuffelException extends RuntimeException {
    private final int status;
    private final String code;
    private final String requestId;

    private DuffelException(int status, String code, String requestId) {
      super("duffel error " + status + " " + code, null, false, false);
      this.status = status;
      this.code = code;
      this.requestId = requestId;
    }

    static DuffelException of(RestClientResponseException e) {
      String code = "";
      String requestId = "";
      try {
        ErrorEnvelope body = e.getResponseBodyAs(ErrorEnvelope.class);
        if (body != null && body.errors() != null && !body.errors().isEmpty()) {
          String found = body.errors().getFirst().code();
          code = found == null ? "" : found;
        }
        if (body != null && body.meta() != null && body.meta().requestId() != null) {
          requestId = body.meta().requestId();
        }
      } catch (RuntimeException ignored) {
        // 오류 본문을 읽지 못하면 상태 코드만으로 나눈다.
      }
      return new DuffelException(e.getStatusCode().value(), code, requestId);
    }

    /** 4xx는 거절, 5xx는 처리됐는지 모르는 실패. */
    GeneralException rejectedOrUnknown() {
      return new GeneralException(
          status >= 500 ? MerchantErrorCode.UNAVAILABLE : MerchantErrorCode.REJECTED);
    }
  }

  // ---- Duffel 요청 형식 ----

  record OrderBody(OrderRequest data) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record OrderRequest(
      String type,
      @JsonProperty("selected_offers") List<String> selectedOffers,
      List<PassengerRequest> passengers,
      @Nullable List<PaymentRequest> payments,
      Map<String, String> metadata) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record PassengerRequest(
      String id,
      String title,
      String gender,
      @JsonProperty("given_name") String givenName,
      @JsonProperty("family_name") String familyName,
      @JsonProperty("born_on") LocalDate bornOn,
      String email,
      @JsonProperty("phone_number") String phoneNumber,
      @JsonProperty("identity_documents") @Nullable List<IdentityDocument> identityDocuments) {}

  record IdentityDocument(
      String type,
      @JsonProperty("unique_identifier") String uniqueIdentifier,
      @JsonProperty("issuing_country_code") String issuingCountryCode,
      @JsonProperty("expires_on") LocalDate expiresOn) {}

  record PaymentRequest(String type, String currency, String amount) {
    static PaymentRequest balance(Money price) {
      return new PaymentRequest("balance", price.currency(), price.toDecimal().toPlainString());
    }
  }

  record PaymentBody(PaymentData data) {}

  record PaymentData(@JsonProperty("order_id") String orderId, PaymentRequest payment) {}

  // ---- Duffel 응답 형식(필요한 필드만) ----

  @JsonIgnoreProperties(ignoreUnknown = true)
  record OfferEnvelope(Offer data) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Offer(
      String id,
      @JsonProperty("total_amount") String totalAmount,
      @JsonProperty("total_currency") String totalCurrency,
      @JsonProperty("expires_at") String expiresAt,
      List<Passenger> passengers,
      @JsonProperty("payment_requirements") PaymentRequirements paymentRequirements,
      @JsonProperty("passenger_identity_documents_required") Boolean identityDocumentsRequired,
      @JsonProperty("supported_passenger_identity_document_types")
          List<String> identityDocumentTypes) {
    Money price() {
      return money(totalAmount, totalCurrency);
    }

    /** 나중에 결제할 수 있다고 분명히 적힌 표만 자리를 잡는다. */
    boolean requiresInstantPayment() {
      return paymentRequirements == null
          || !Boolean.FALSE.equals(paymentRequirements.requiresInstantPayment());
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Passenger(String id) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record PaymentRequirements(
      @JsonProperty("requires_instant_payment") Boolean requiresInstantPayment) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record OrderEnvelope(Order data) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record OrdersEnvelope(List<Order> data) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Order(
      String id,
      @JsonProperty("booking_reference") String bookingReference,
      @JsonProperty("total_amount") String totalAmount,
      @JsonProperty("total_currency") String totalCurrency,
      @JsonProperty("payment_status") PaymentStatus paymentStatus,
      @JsonProperty("cancelled_at") String cancelledAt,
      Cancellation cancellation,
      Map<String, String> metadata) {
    Money price() {
      return money(totalAmount, totalCurrency);
    }

    boolean awaitingPayment() {
      return paymentStatus != null && Boolean.TRUE.equals(paymentStatus.awaitingPayment());
    }

    @Nullable String meta(String key) {
      return metadata == null ? null : metadata.get(key);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record PaymentStatus(
      @JsonProperty("awaiting_payment") Boolean awaitingPayment,
      @JsonProperty("payment_required_by") String paymentRequiredBy) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record PaymentEnvelope(Payment data) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Payment(String id, String status) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record CancellationEnvelope(Cancellation data) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Cancellation(
      String id,
      @JsonProperty("refund_amount") String refundAmount,
      @JsonProperty("refund_currency") String refundCurrency,
      @JsonProperty("refund_to") String refundTo,
      @JsonProperty("confirmed_at") String confirmedAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorEnvelope(List<ErrorItem> errors, ErrorMeta meta) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorItem(String type, String code) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorMeta(@JsonProperty("request_id") String requestId) {}
}
