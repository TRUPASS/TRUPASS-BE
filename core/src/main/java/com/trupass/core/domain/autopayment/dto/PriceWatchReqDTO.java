package com.trupass.core.domain.autopayment.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.PriceWatchSchedule;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

public final class PriceWatchReqDTO {
  private static final int DEFAULT_HOUR = 9;

  private PriceWatchReqDTO() {}

  /** 서명할 조건({@code POST /price-watches/signing-options}). */
  public record Terms(
      @Schema(description = "조건을 가져올 끝난 검색") @NotNull Long searchId,
      @NotNull @Positive Integer versionNo,
      @Schema(description = "항공 + 숙소 합계가 이 금액(원) 이하일 때 결제한다", example = "450000") @NotNull @Positive
          Long targetAmount,
      @Schema(description = "이날(한국 시간)까지 찾는다. 내일부터 30일 안, 출발일 전날까지") @NotNull LocalDate deadline,
      @Schema(description = "탑승객 · 투숙객으로 넣을 여행자. 검색한 인원과 같아야 한다") @NotEmpty @Size(max = 10)
          List<@NotNull Long> travelerIds,
      @Schema(description = "다시 검색하는 간격(시간). 12 또는 24. 없으면 12", nullable = true)
          @Nullable Integer intervalHours,
      @Schema(
              description = "다시 검색할 시간대(한국 시간, 0~23시). 간격이 12시간이면 12시간 뒤에도 검색하므로 9와 21은 같다. 없으면 9",
              nullable = true)
          @Min(0)
          @Max(23)
          @Nullable Integer checkHour,
      @Schema(description = "안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분). 3~7. 없으면 3", nullable = true)
          @Min(3)
          @Max(7)
          @Nullable Integer waitMinutes,
      @Schema(
              description =
                  "밤(23시~8시)에도, 기다리는 동안 멈추지 않으면 자동으로 결제하는 데 동의. 검색하는 시각이 밤에 걸리면 true여야 한다. 없으면 false",
              nullable = true)
          @Nullable Boolean nightPaymentAgreed,
      @Schema(description = "판매자에게 여행자 개인정보를 제공하는 데 동의. true여야 한다")
          @NotNull
          @AssertTrue(message = "판매자에게 개인정보를 제공하는 데 동의해야 걸 수 있습니다.")
          Boolean personalInfoAgreed) {

    @AssertTrue(message = "재검색 간격은 12시간이나 24시간입니다.")
    @JsonIgnore
    public boolean isIntervalSupported() {
      return intervalHours == null
          || intervalHours == PriceWatchSchedule.HALF_DAY
          || intervalHours == PriceWatchSchedule.DAY;
    }

    /** 고른 간격과 시간대. 고르지 않은 것은 기본값(12시간, 오전 · 오후 9시대)이다. */
    public PriceWatchSchedule chosenSchedule() {
      int interval = intervalHours == null ? PriceWatchSchedule.HALF_DAY : intervalHours;
      int hour = checkHour == null ? DEFAULT_HOUR : checkHour;
      return new PriceWatchSchedule(interval, hour % interval, 0);
    }

    public int chosenWaitMinutes() {
      return waitMinutes == null ? AutoPayment.DEFAULT_WAIT_MINUTES : waitMinutes;
    }

    public boolean agreedToNight() {
      return Boolean.TRUE.equals(nightPaymentAgreed);
    }

    @AssertTrue(message = "같은 여행자를 두 번 넣을 수 없습니다.")
    @JsonIgnore
    public boolean isTravelersDistinct() {
      return travelerIds == null || new HashSet<>(travelerIds).size() == travelerIds.size();
    }
  }

  /**
   * 조건부 자동 결제 걸기({@code POST /price-watches}).
   *
   * @param signingRequestId 서명 준비가 준 값
   * @param credential 브라우저의 {@code navigator.credentials.get()} 결과(AuthenticationResponseJSON) 그대로
   */
  public record Register(
      @NotBlank @Size(max = 64) String signingRequestId,
      @Schema(
              type = "object",
              description = "startAuthentication() 이 돌려준 AuthenticationResponseJSON 그대로")
          @NotNull
          JsonNode credential) {}
}
