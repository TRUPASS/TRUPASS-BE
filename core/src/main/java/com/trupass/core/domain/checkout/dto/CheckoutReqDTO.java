package com.trupass.core.domain.checkout.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;

public final class CheckoutReqDTO {
  private CheckoutReqDTO() {}

  @Schema(description = "예약 취소")
  public record CancelCheckout(
      @Schema(description = "취소 확인 화면에서 본 환불 금액(견적의 refundAmount)", example = "450000")
          @NotNull
          @PositiveOrZero
          Long refundAmount) {}

  @Schema(description = "주문 만들기(승인 화면 준비)")
  public record CreateCheckout(
      @Schema(description = "검색 ID", example = "12") @NotNull Long searchId,
      @Schema(description = "검색 버전 번호. 이 버전에서 지금 고른 조합을 주문한다", example = "1") @NotNull @Min(1)
          Integer versionNo,
      @Schema(description = "탑승객 · 투숙객으로 넣을 여행자 ID. 검색 인원과 같은 수, 중복 없이", example = "[3, 4]")
          @NotEmpty
          @Size(max = 10)
          List<@NotNull Long> travelerIds,
      @Schema(
              description = "판매자(항공사 · 숙소)에게 여행자 개인정보를 제공하는 데 동의. true여야 주문할 수 있다",
              example = "true")
          @NotNull
          @AssertTrue(message = "판매자에게 개인정보를 제공하는 데 동의해야 주문할 수 있습니다.")
          Boolean personalInfoAgreed) {

    @JsonIgnore
    @AssertTrue(message = "같은 여행자를 두 번 넣을 수 없습니다.")
    @Schema(hidden = true)
    public boolean isTravelerIdsDistinct() {
      return travelerIds == null || new HashSet<>(travelerIds).size() == travelerIds.size();
    }
  }
}
