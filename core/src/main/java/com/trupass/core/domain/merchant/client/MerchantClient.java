package com.trupass.core.domain.merchant.client;

import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.common.IdempotencyKey;
import java.util.List;

/**
 * 판매자(항공·숙소·체험) 연동. service는 이 인터페이스만 안다.
 *
 * <p>구현체: {@code trupass.clients.merchant=mock}(mock-merchant HTTP) | {@code supplier}(항공은 Duffel,
 * 숙소는 LiteAPI). 연결은 {@code global/config/ClientConfig}에서만 한다.
 *
 * <p>공통 계약
 *
 * <ul>
 *   <li>상태를 바꾸는 호출은 {@link IdempotencyKey}를 {@code Idempotency-Key} 헤더로 보낸다. 같은 키로 재시도하면 판매자는 첫 응답을
 *       돌려준다.
 *   <li>실패는 {@code GeneralException(MerchantErrorCode.XXX)}로 던지고, 코드로 재시도/되돌리기 여부를 판단한다.
 * </ul>
 */
public interface MerchantClient {

  /** 이 종류의 새 주문을 맡는 판매자 번호. 이미 만든 주문은 적어 둔 판매자 번호로 부른다. */
  String merchantFor(OfferCategory category);

  /** 조건에 맞는 상품을 찾는다. 부작용이 없으므로 멱등키가 필요 없다. */
  List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request);

  /**
   * 검색에서 고른 상품의 견적을 받는다. 판매자가 그 상품을 지금 얼마에 파는지 확정하고, 견적의 {@code offerId}로 {@link #hold}를 잡는다. 견적
   * 금액은 요청 금액과 다를 수 있다(그사이 값이 바뀌었다). 돈 · 재고는 움직이지 않는다.
   */
  MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request);

  /** 재고를 잡는다(HOLD). 돈은 움직이지 않는다. 재고가 없으면 SOLD_OUT으로 실패한다. */
  MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request);

  /** HOLD 되돌리기. 잡아 둔 재고를 놓는다. 이미 해제·만료된 hold에도 성공해야 한다(멱등). */
  void release(String merchantId, String holdId, IdempotencyKey idempotencyKey);

  /** Trupass → 판매자 대금 지급(PAY). Duffel은 잔액 결제, Mock은 가짜 정산이다. */
  MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request);

  /** 대금을 지급한 hold를 예약으로 확정한다(CONFIRM). */
  MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey);

  /**
   * 확정된 예약을 지금 취소하면 돌려받을 금액을 묻는다. 예약은 그대로다. 취소할 수 없는 예약이면 REJECTED로 실패한다. 실제로 돌려받은 금액은 {@link
   * #cancel}의 응답을 따른다(그사이 수수료가 바뀔 수 있다).
   */
  MerchantClientResDTO.CancellationQuote quoteCancellation(String merchantId, String bookingId);

  /** 확정된 예약을 취소한다(CONFIRM/PAY 되돌리기, 사용자의 예약 취소). 판매자 환불 금액이 있으면 함께 돌려준다. */
  MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey);
}
