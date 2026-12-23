package com.trupass.core.domain.merchant.client.dto;

import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** {@code MerchantClient}가 돌려주는 응답 형식. */
public final class MerchantClientResDTO {
  private MerchantClientResDTO() {}

  /**
   * 판매자가 제시한 상품 1건. 금액은 반드시 상품 ID와 함께 다닌다.
   *
   * @param expiresAt 상품 유효 기한. 없으면 null.
   */
  public record Offer(
      String offerId,
      String merchantId,
      OfferCategory category,
      String title,
      Money price,
      Instant expiresAt) {}

  /**
   * 견적. {@code offerId}로 hold를 잡는다.
   *
   * @param amount 판매자가 확정한 금액. 요청 금액과 다를 수 있다.
   * @param expiresAt 이 시각이 지나면 hold를 잡지 못한다.
   */
  public record Quote(
      String offerId,
      String merchantId,
      OfferCategory category,
      String title,
      Money amount,
      Instant expiresAt) {}

  /** 재고만 잡은 상태. 돈은 아직 움직이지 않았다. {@code expiresAt}이 지나면 판매자가 자동 해제한다. */
  public record Hold(
      String holdId, String merchantId, String offerId, Money amount, Instant expiresAt) {}

  /** Trupass → 판매자 대금 지급 결과. */
  public record Payment(String holdId, Money amount, Instant paidAt) {}

  /**
   * 확정된 예약.
   *
   * @param bookingId 취소할 때 쓰는 판매자 쪽 번호.
   * @param reference 여행자가 항공사 · 호텔에 말하는 예약번호. 따로 없으면 {@code null}({@code bookingId}를 보여 준다).
   */
  public record Booking(
      String bookingId,
      @Nullable String reference,
      String holdId,
      String merchantId,
      Instant confirmedAt) {}

  /** 지금 취소하면 돌려받을 금액. 수수료는 예약 금액에서 이것을 뺀 값이다. */
  public record CancellationQuote(String bookingId, Money refundAmount) {}

  /**
   * 예약 취소 결과.
   *
   * @param refundedAmount 판매자가 돌려준 금액. 없으면 null.
   */
  public record Cancellation(String bookingId, Money refundedAmount, Instant cancelledAt) {}
}
