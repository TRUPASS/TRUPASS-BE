package com.trupass.core.domain.autopayment.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

public final class PriceWatchReqDTO {
  private PriceWatchReqDTO() {}

  /** 조건부 자동 결제 걸기. */
  public record Register(
      @Schema(description = "조건을 가져올 끝난 검색") @NotNull Long searchId,
      @NotNull @Positive Integer versionNo,
      @Schema(description = "항공 + 숙소 합계가 이 금액(원) 이하일 때 결제한다", example = "450000") @NotNull @Positive
          Long targetAmount,
      @Schema(description = "이날(한국 시간)까지 찾는다. 내일부터 30일 안, 출발일 전날까지") @NotNull LocalDate deadline,
      @Schema(description = "탑승객 · 투숙객으로 넣을 여행자. 검색한 인원과 같아야 한다") @NotEmpty @Size(max = 10)
          List<@NotNull Long> travelerIds,
      @Schema(description = "판매자에게 여행자 개인정보를 제공하는 데 동의. true여야 한다")
          @NotNull
          @AssertTrue(message = "판매자에게 개인정보를 제공하는 데 동의해야 걸 수 있습니다.")
          Boolean personalInfoAgreed) {

    @AssertTrue(message = "같은 여행자를 두 번 넣을 수 없습니다.")
    @JsonIgnore
    public boolean isTravelersDistinct() {
      return travelerIds == null || new HashSet<>(travelerIds).size() == travelerIds.size();
    }
  }
}
