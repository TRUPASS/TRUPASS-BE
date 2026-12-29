package com.trupass.core.domain.autopayment.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.trupass.core.domain.autopayment.entity.AutoPayment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class AutoPaymentReqDTO {
  private AutoPaymentReqDTO() {}

  /** 서명할 조건({@code POST /auto-payments/signing-options}). 문장은 {@code POST /searches}와 같다. */
  @Schema(name = "AutoPaymentTermsRequest")
  public record Terms(
      @NotBlank @Size(max = 500) String flightSentence,
      @NotNull @Size(max = 500) String staySentence,
      @NotNull @Size(max = 500) String experienceSentence,
      @Schema(description = "탑승객 · 투숙객으로 넣을 여행자. 검색할 인원과 같아야 한다") @NotEmpty @Size(max = 10)
          List<@NotNull Long> travelerIds,
      @Schema(
              description = "확정 금액(항공 + 숙소)이 이 금액(원)을 넘으면 결제하지 않는다. 결제 권한의 1회 한도까지",
              example = "1000000")
          @NotNull
          @Positive
          Long maxAmount,
      @Schema(description = "안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분). 3~7. 없으면 3", nullable = true)
          @Min(3)
          @Max(7)
          @Nullable Integer waitMinutes,
      @Schema(description = "판매자(항공사 · 숙소)에게 여행자 개인정보를 제공하는 데 동의. true여야 한다")
          @NotNull
          @AssertTrue(message = "판매자에게 개인정보를 제공하는 데 동의해야 자동 결제를 켤 수 있습니다.")
          Boolean personalInfoAgreed) {

    public int chosenWaitMinutes() {
      return waitMinutes == null ? AutoPayment.DEFAULT_WAIT_MINUTES : waitMinutes;
    }

    @AssertTrue(message = "같은 여행자를 두 번 넣을 수 없습니다.")
    @JsonIgnore
    public boolean isTravelersDistinct() {
      return travelerIds == null || new HashSet<>(travelerIds).size() == travelerIds.size();
    }
  }

  /** 메일 링크로 멈추기. */
  public record CancelByToken(
      @Schema(description = "메일 링크의 # 뒤에 있는 token 값") @NotBlank @Size(max = 100) String token) {

    /** 토큰이 로그에 남지 않게 한다. */
    @Override
    public String toString() {
      return "CancelByToken[]";
    }
  }
}
