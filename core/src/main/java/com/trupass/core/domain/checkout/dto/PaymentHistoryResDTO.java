package com.trupass.core.domain.checkout.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class PaymentHistoryResDTO {
  private PaymentHistoryResDTO() {}

  @Schema(description = "결제 내역")
  public record PaymentPage(
      @Schema(description = "최근 주문 순") List<PaymentRow> items,
      @Schema(description = "다음 쪽을 읽을 때 before 에 넣는 값. 더 없으면 null", nullable = true)
          @Nullable Long nextBefore) {}

  /** 결제가 지금 어떤 상태인가. */
  public enum PaymentStatus {
    /** 결제했고 예약하는 중 */
    PROCESSING,
    /** 결제 완료 */
    PAID,
    /** 돌려주는 중(예약에 실패했거나 사용자가 취소했다) */
    REFUNDING,
    /** 모두 돌려줌 */
    REFUNDED,
    /** 취소 수수료를 떼고 돌려줌. 수수료가 전액이면 refundedAmount 가 0 이다 */
    PARTIALLY_REFUNDED,
    /** 운영자가 확인 중 */
    UNDER_REVIEW
  }

  @Schema(description = "결제 한 건(주문 한 건)")
  public record PaymentRow(
      Long checkoutId,
      @Schema(description = "주문번호", example = "TP-20261110-0417") String orderNo,
      @Schema(description = "주문 이름", example = "도쿄 3박 4일") String orderName,
      PaymentStatus status,
      @Schema(description = "결제 금액") long amount,
      @Schema(description = "돌려준 금액. 없으면 0") long refundedAmount,
      String currency,
      @Schema(description = "카드사", nullable = true) @Nullable String cardCompany,
      @Schema(description = "카드 끝 네 자리", nullable = true) @Nullable String cardLast4,
      @Schema(description = "결제 시각. 결제됐는지 확인 중이면 null", nullable = true) @Nullable Instant paidAt,
      @Schema(description = "마지막으로 돌려준 시각", nullable = true) @Nullable Instant refundedAt,
      @Schema(
              description =
                  "내 여행 ID. 예약이 끝난 적 없는 주문이면 null. 있으면 여행 상세와 영수증(GET /trips/{tripId}/documents)을 볼 수 있다",
              nullable = true)
          @Nullable Long tripId) {}
}
