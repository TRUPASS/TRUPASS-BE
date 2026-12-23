package com.trupass.core.domain.merchant.client.mock;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code mock-merchant} 서버(HTTP)를 부르는 구현체. 상태를 바꾸는 호출은 멱등키를 {@code Idempotency-Key} 헤더로 보낸다. 같은 키로
 * 다시 보내면 mock-merchant가 첫 응답을 돌려준다.
 *
 * <p>mock-merchant의 에러({@code {"code":"SOLD_OUT"}})를 {@link MerchantErrorCode}로 바꾼다. 409 SOLD_OUT은
 * 품절, 410은 hold 만료, 404는 상품 없음, 그 밖의 4xx는 거절, 504와 읽기 시간 초과는 시간 초과, 5xx와 연결 실패는 판매자 오류다.
 */
public class MockMerchantClient implements MerchantClient {
  private static final Logger log = LoggerFactory.getLogger(MockMerchantClient.class);

  private final RestClient restClient;
  private final String flightMerchantId;
  private final String stayMerchantId;

  /**
   * @param flightMerchantId 항공 주문을 맡길 판매자
   * @param stayMerchantId 숙소 주문을 맡길 판매자
   */
  public MockMerchantClient(RestClient restClient, String flightMerchantId, String stayMerchantId) {
    this.restClient = restClient;
    this.flightMerchantId = flightMerchantId;
    this.stayMerchantId = stayMerchantId;
  }

  @Override
  public String merchantFor(OfferCategory category) {
    return category == OfferCategory.FLIGHT ? flightMerchantId : stayMerchantId;
  }

  @Override
  public List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request) {
    List<MerchantDto> merchants =
        call(() ->
            restClient
                .get()
                .uri("/merchants")
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(new ParameterizedTypeReference<List<MerchantDto>>() {}));
    List<MerchantClientResDTO.Offer> offers = new ArrayList<>();
    for (MerchantDto merchant : merchants == null ? List.<MerchantDto>of() : merchants) {
      if (!request.categories().contains(merchant.category())) {
        continue;
      }
      List<OfferDto> found =
          call(() ->
              restClient
                  .get()
                  .uri("/merchants/{merchantId}/offers", merchant.merchantId())
                  .accept(MediaType.APPLICATION_JSON)
                  .retrieve()
                  .body(new ParameterizedTypeReference<List<OfferDto>>() {}));
      for (OfferDto offer : found == null ? List.<OfferDto>of() : found) {
        offers.add(
            new MerchantClientResDTO.Offer(
                offer.offerId(),
                offer.merchantId(),
                offer.category(),
                offer.title(),
                new Money(offer.amount(), offer.currency()),
                null));
      }
    }
    return offers;
  }

  @Override
  public MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request) {
    QuoteDto quote =
        call(() ->
            restClient
                .post()
                .uri("/merchants/{merchantId}/quotes", request.merchantId())
                .headers(request.idempotencyKey().asHeader())
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    new QuoteRequestDto(
                        request.title(), request.amount().amount(), request.amount().currency()))
                .retrieve()
                .body(QuoteDto.class));
    return new MerchantClientResDTO.Quote(
        quote.offerId(),
        quote.merchantId(),
        quote.category(),
        quote.title(),
        new Money(quote.amount(), quote.currency()),
        quote.expiresAt());
  }

  @Override
  public MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request) {
    HoldDto hold =
        call(() ->
            restClient
                .post()
                .uri("/merchants/{merchantId}/holds", request.merchantId())
                .headers(request.idempotencyKey().asHeader())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new HoldRequestDto(request.offerId(), request.quantity()))
                .retrieve()
                .body(HoldDto.class));
    return new MerchantClientResDTO.Hold(
        hold.holdId(),
        hold.merchantId(),
        hold.offerId(),
        new Money(hold.amount(), hold.currency()),
        hold.expiresAt());
  }

  @Override
  public void release(String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    call(() ->
        restClient
            .post()
            .uri("/holds/{holdId}/release", holdId)
            .headers(idempotencyKey.asHeader())
            .retrieve()
            .body(HoldDto.class));
  }

  @Override
  public MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request) {
    HoldDto hold =
        call(() ->
            restClient
                .post()
                .uri("/holds/{holdId}/pay", request.holdId())
                .headers(request.idempotencyKey().asHeader())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PayRequestDto(request.amount().amount(), request.amount().currency()))
                .retrieve()
                .body(HoldDto.class));
    return new MerchantClientResDTO.Payment(
        hold.holdId(), new Money(hold.amount(), hold.currency()), Instant.now());
  }

  @Override
  public MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    BookingDto booking =
        call(() ->
            restClient
                .post()
                .uri("/holds/{holdId}/confirm", holdId)
                .headers(idempotencyKey.asHeader())
                .retrieve()
                .body(BookingDto.class));
    return new MerchantClientResDTO.Booking(
        booking.bookingId(), null, booking.holdId(), booking.merchantId(), booking.updatedAt());
  }

  @Override
  public MerchantClientResDTO.CancellationQuote quoteCancellation(
      String merchantId, String bookingId) {
    CancellationQuoteDto quote =
        call(() ->
            restClient
                .get()
                .uri("/bookings/{bookingId}/cancellation", bookingId)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(CancellationQuoteDto.class));
    return new MerchantClientResDTO.CancellationQuote(
        quote.bookingId(), new Money(quote.refundAmount(), quote.currency()));
  }

  @Override
  public MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey) {
    BookingDto booking =
        call(() ->
            restClient
                .post()
                .uri("/bookings/{bookingId}/cancel", bookingId)
                .headers(idempotencyKey.asHeader())
                .retrieve()
                .body(BookingDto.class));
    return new MerchantClientResDTO.Cancellation(
        booking.bookingId(),
        booking.refundAmount() == null
            ? null
            : new Money(booking.refundAmount(), booking.currency()),
        booking.updatedAt());
  }

  private <T> T call(Supplier<T> request) {
    T response;
    try {
      response = request.get();
    } catch (RestClientResponseException e) {
      MerchantErrorCode code = toErrorCode(e);
      log.info("mock-merchant call failed: status={} code={}", e.getStatusCode().value(), code);
      throw new GeneralException(code, e);
    } catch (ResourceAccessException e) {
      throw new GeneralException(
          isTimeout(e) ? MerchantErrorCode.TIMEOUT : MerchantErrorCode.UNAVAILABLE, e);
    } catch (RestClientException e) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE, e);
    }
    if (response == null) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return response;
  }

  static MerchantErrorCode toErrorCode(RestClientResponseException e) {
    int status = e.getStatusCode().value();
    String code = errorCodeOf(e);
    if (status == HttpStatus.GATEWAY_TIMEOUT.value()) {
      return MerchantErrorCode.TIMEOUT;
    }
    // 같은 멱등키의 첫 요청이 아직 처리 중이면 결과를 모른다. 잠시 뒤 같은 키로 다시 물어볼 수 있게 판매자 오류로 본다.
    if (status >= 500 || "IDEMPOTENCY_IN_PROGRESS".equals(code)) {
      return MerchantErrorCode.UNAVAILABLE;
    }
    if ("SOLD_OUT".equals(code)) {
      return MerchantErrorCode.SOLD_OUT;
    }
    if (status == HttpStatus.GONE.value() || "HOLD_EXPIRED".equals(code)) {
      return MerchantErrorCode.HOLD_EXPIRED;
    }
    if ("OFFER_NOT_FOUND".equals(code) || "MERCHANT_NOT_FOUND".equals(code)) {
      return MerchantErrorCode.OFFER_NOT_FOUND;
    }
    return MerchantErrorCode.REJECTED;
  }

  private static String errorCodeOf(RestClientResponseException e) {
    try {
      ErrorDto error = e.getResponseBodyAs(ErrorDto.class);
      return error == null ? null : error.code();
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  private static boolean isTimeout(Throwable error) {
    for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
      if (e instanceof SocketTimeoutException || e instanceof HttpTimeoutException) {
        return true;
      }
    }
    return false;
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record MerchantDto(String merchantId, String name, OfferCategory category) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record OfferDto(
      String offerId,
      String merchantId,
      OfferCategory category,
      String title,
      long amount,
      String currency) {}

  record QuoteRequestDto(String title, long amount, String currency) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record QuoteDto(
      String offerId,
      String merchantId,
      OfferCategory category,
      String title,
      long amount,
      String currency,
      Instant expiresAt) {}

  record HoldRequestDto(String offerId, int quantity) {}

  record PayRequestDto(long amount, String currency) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record HoldDto(
      String holdId,
      String merchantId,
      String offerId,
      long amount,
      String currency,
      String status,
      Instant expiresAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record BookingDto(
      String bookingId,
      String holdId,
      String merchantId,
      String status,
      long amount,
      Long refundAmount,
      String currency,
      Instant updatedAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record CancellationQuoteDto(String bookingId, long refundAmount, String currency) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record ErrorDto(String code, String message) {}
}
