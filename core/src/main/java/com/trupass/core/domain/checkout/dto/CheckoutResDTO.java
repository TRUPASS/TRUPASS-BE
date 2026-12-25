package com.trupass.core.domain.checkout.dto;

import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class CheckoutResDTO {
  private CheckoutResDTO() {}

  @Schema(description = "승인 화면. 판매자별 금액 · 항목을 보여 주고 사용자가 한 번 승인한다")
  public record CheckoutDraft(
      Long checkoutId,
      @Schema(description = "DRAFT") String status,
      @Schema(description = "PG 결제에 보내는 주문 이름") String orderName,
      List<CheckoutDraftItem> items,
      @Schema(description = "결제 합계(판매자 견적의 합)") long totalAmount,
      String currency,
      @Schema(description = "검색에서 본 금액과 견적이 다른 항목이 있는지. true면 바뀐 금액을 보여 주고 승인을 받는다")
          boolean priceChanged,
      @Schema(description = "승인할 때 패스키 재확인이 필요한지(결제 권한의 승인 방식이 결제마다 패스키)") boolean passkeyRequired,
      @Schema(description = "이 시각까지 승인해야 한다(판매자 견적 만료)") Instant expiresAt,
      CheckoutCard card,
      List<CheckoutDraftTraveler> travelers) {}

  @Schema(description = "주문 항목 하나(판매자마다 하나)")
  public record CheckoutDraftItem(
      String merchantId,
      OfferCategory category,
      String title,
      @Schema(description = "판매자 견적 금액(전체 인원 · 전체 기간)") long amount,
      @Schema(description = "검색에서 본 금액") long searchedAmount) {}

  @Schema(description = "결제할 카드(결제 권한에 연결된 카드)")
  public record CheckoutCard(String cardCompany, String cardLast4) {}

  @Schema(description = "주문에 넣은 여행자. 여권번호는 끝 4자리만 보인다")
  public record CheckoutDraftTraveler(
      Long travelerId,
      @Schema(nullable = true) @Nullable String nameKo,
      String familyName,
      String givenName,
      @Schema(nullable = true) @Nullable String passportNumberMasked,
      @Schema(
              description =
                  "해외 여행인데 입국일부터 6개월 안에 여권이 만료되는지. 6개월 이상을 요구하는 나라가 있어, true면 목적지의 입국 조건을 "
                      + "확인하라고 알린다. 결제는 막지 않는다")
          boolean passportExpiresSoon) {}

  @Schema(description = "주문 진행 상태. 결제 진행 화면이 승인 뒤 끝날 때까지 다시 읽는다")
  public record CheckoutProgress(
      Long checkoutId,
      @Schema(
              description =
                  "DRAFT | IN_PROGRESS | COMPENSATING | CANCELLING | COMPLETED | COMPENSATED | CANCELLED | "
                      + "NEEDS_MANUAL_REVIEW. IN_PROGRESS · COMPENSATING · CANCELLING 이면 다시 읽는다")
          String status,
      long totalAmount,
      String currency,
      @Schema(description = "실패한 단계의 에러 코드", nullable = true) @Nullable String failureCode,
      @Schema(description = "주문 항목(판매자마다 하나). steps 와 merchantId 로 맞춘다. 상태와 상관없이 늘 준다")
          List<CheckoutDraftItem> items,
      List<CheckoutProgressStep> steps,
      Instant createdAt,
      @Schema(nullable = true) @Nullable Instant approvedAt,
      @Schema(description = "AI 자동 결제로 승인된 주문이면 true. 직접 승인했거나 승인 전이면 false") boolean autoPaid,
      @Schema(nullable = true) @Nullable Instant finishedAt,
      @Schema(description = "마지막 예약 취소 요청. 취소를 요청한 적이 없으면 null", nullable = true)
          @Nullable CheckoutCancellation cancellation,
      @Schema(
              description =
                  "승인 전 초안. status 가 DRAFT 일 때만 있고 POST /checkouts 의 응답과 같다. 승인한 뒤에는 null",
              nullable = true)
          @Nullable CheckoutDraft draft) {}

  @Schema(description = "예약 취소 요청의 진행과 결과")
  public record CheckoutCancellation(
      Instant requestedAt,
      @Schema(description = "요청할 때 확인한 환불 금액") long agreedRefundAmount,
      @Schema(description = "실제로 돌려준 금액. 아직이면 null", nullable = true) @Nullable Long refundedAmount,
      @Schema(description = "취소가 끝난 시각. CANCELLED가 아니면 null", nullable = true)
          @Nullable Instant cancelledAt,
      @Schema(
              description =
                  "취소하지 못한 까닭. status가 COMPLETED면 판매자가 거절해 예약이 그대로 남은 것이고, NEEDS_MANUAL_REVIEW면 운영자가 확인한다",
              nullable = true)
          @Nullable String errorCode) {}

  @Schema(description = "지금 취소하면 돌려받을 금액. 취소 확인 화면에 보여 준다")
  public record CheckoutCancellationQuote(
      Long checkoutId,
      @Schema(description = "결제한 금액") long totalAmount,
      @Schema(description = "돌려받을 금액. 취소를 요청할 때 그대로 보낸다") long refundAmount,
      @Schema(description = "판매자 취소 수수료 합계") long feeAmount,
      String currency,
      List<CheckoutCancellationItem> items) {}

  @Schema(description = "항목별 환불 예상")
  public record CheckoutCancellationItem(
      OfferCategory category,
      String title,
      @Schema(description = "결제한 금액") long amount,
      long refundAmount,
      @Schema(description = "판매자 취소 수수료") long feeAmount) {}

  @Schema(description = "진행 단계 하나")
  public record CheckoutProgressStep(
      @Schema(description = "HOLD | COLLECT | PAY | CONFIRM") String type,
      @Schema(description = "판매자. trupass면 사용자 결제(COLLECT)") String merchantId,
      @Schema(description = "PENDING | SUCCEEDED | FAILED | COMPENSATED | COMPENSATION_FAILED")
          String status,
      @Schema(nullable = true) @Nullable String errorCode) {}
}
