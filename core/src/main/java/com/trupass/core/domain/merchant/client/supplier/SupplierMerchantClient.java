package com.trupass.core.domain.merchant.client.supplier;

import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.common.IdempotencyKey;
import java.util.List;

/**
 * 실제 공급사로 예약하는 구현체. 항공은 Duffel, 숙소는 LiteAPI에 맡긴다. 주문에 적힌 판매자 번호로 나눠 부르고, 두 곳이 아니면(Mock 판매자로 예약해 둔
 * 주문) mock-merchant를 부른다. 그래야 설정을 바꾼 뒤에도 앞서 만든 주문을 이어 가고 취소할 수 있다.
 */
public final class SupplierMerchantClient implements MerchantClient {
  public static final String FLIGHT = "DUFFEL";
  public static final String STAY = "LITEAPI";

  private final MerchantClient flight;
  private final MerchantClient stay;
  private final MerchantClient others;

  public SupplierMerchantClient(MerchantClient flight, MerchantClient stay, MerchantClient others) {
    this.flight = flight;
    this.stay = stay;
    this.others = others;
  }

  private MerchantClient of(String merchantId) {
    return switch (merchantId) {
      case FLIGHT -> flight;
      case STAY -> stay;
      default -> others;
    };
  }

  @Override
  public String merchantFor(OfferCategory category) {
    return switch (category) {
      case FLIGHT -> FLIGHT;
      case STAY -> STAY;
      default -> others.merchantFor(category);
    };
  }

  /** 상품 검색은 {@code domain/search}가 한다. 여기서는 Mock 상품을 섞지 않고 비워 둔다. */
  @Override
  public List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request) {
    return List.of();
  }

  @Override
  public MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request) {
    return of(request.merchantId()).quote(request);
  }

  @Override
  public MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request) {
    return of(request.merchantId()).hold(request);
  }

  @Override
  public void release(String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    of(merchantId).release(merchantId, holdId, idempotencyKey);
  }

  @Override
  public MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request) {
    return of(request.merchantId()).pay(request);
  }

  @Override
  public MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    return of(merchantId).confirm(merchantId, holdId, idempotencyKey);
  }

  @Override
  public MerchantClientResDTO.CancellationQuote quoteCancellation(
      String merchantId, String bookingId) {
    return of(merchantId).quoteCancellation(merchantId, bookingId);
  }

  @Override
  public MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey) {
    return of(merchantId).cancel(merchantId, bookingId, idempotencyKey);
  }
}
