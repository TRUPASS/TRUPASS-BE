package com.trupass.core.domain.autopayment.dto;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.PriceWatchTerms;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class PriceWatchResDTO {
  private PriceWatchResDTO() {}

  /** 서명 준비. {@code publicKey}를 startAuthentication()에 그대로 넘긴다. */
  public record SigningOptions(
      String signingRequestId,
      Terms terms,
      @Schema(description = "서명 원문(정규화한 JSON). challenge는 이 원문 UTF-8 바이트의 SHA-256이다")
          String signedPayload,
      StepUpResDTO.RequestOptions publicKey,
      Instant expiresAt) {}

  @Schema(description = "서명할 조건. 화면에 그대로 보여 준다")
  public record Terms(
      Long searchId,
      int versionNo,
      String destination,
      LocalDate departureDate,
      LocalDate returnDate,
      long targetAmount,
      String currency,
      LocalDate deadline,
      List<Long> travelerIds,
      int intervalHours,
      @Schema(description = "매일 다시 검색하는 시각(한국 시간). 분은 서버가 정한다", example = "[\"09:17\", \"21:17\"]")
          List<String> checkTimes,
      @Schema(description = "안내 메일을 보낸 뒤 이만큼(분) 멈추지 않으면 결제한다") int waitMinutes,
      @Schema(description = "밤(23시~8시)에도 결제하는 데 동의했는지") boolean nightPaymentAgreed) {

    public static Terms of(PriceWatchTerms t) {
      return new Terms(
          t.searchId(),
          t.versionNo(),
          t.destination(),
          t.departureDate(),
          t.returnDate(),
          t.targetAmount(),
          t.currency(),
          t.deadline(),
          t.travelerIds(),
          t.schedule().intervalHours(),
          t.schedule().times().stream().map(LocalTime::toString).toList(),
          t.waitMinutes(),
          t.nightPaymentAgreed());
    }
  }

  @Schema(description = "조건부 자동 결제 한 건")
  public record PriceWatchInfo(
      Long priceWatchId,
      @Schema(
              description =
                  "WATCHING(다음 회차를 기다림) | SEARCHING(다시 검색하는 중) | BUYING(목표가에 닿아 자동 결제로 넘김) | COMPLETED(예약 "
                      + "확정) | EXPIRED(기한까지 목표가에 닿지 않음) | CANCELLED(사용자가 멈춤) | FAILED(결제할 수 없거나 실패)")
          PriceWatchStatus status,
      @Schema(description = "CANCELLED · FAILED의 까닭. 자동 결제의 reason과 같은 값이다", nullable = true)
          @Nullable AutoPaymentReason reason,
      @Schema(description = "조건을 가져온 검색") Long sourceSearchId,
      int sourceVersionNo,
      String destination,
      LocalDate departureDate,
      LocalDate returnDate,
      long targetAmount,
      String currency,
      @Schema(description = "이날(한국 시간)까지 찾는다") LocalDate deadline,
      @Schema(description = "다시 검색하는 간격(시간). 12 또는 24") int intervalHours,
      @Schema(description = "매일 다시 검색하는 시각(한국 시간)", example = "[\"09:17\", \"21:17\"]")
          List<String> checkTimes,
      @Schema(description = "안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분)") int waitMinutes,
      @Schema(description = "밤(23시~8시)에도 결제하는 데 동의했는지") boolean nightPaymentAgreed,
      @Schema(description = "지금까지 다시 검색한 횟수") int roundCount,
      @Schema(description = "마지막으로 본 가격. 조건을 지킨 조합이 없었으면 null", nullable = true)
          @Nullable Long lastAmount,
      @Schema(description = "지금까지 본 가장 싼 가격", nullable = true) @Nullable Long lowestAmount,
      @Schema(nullable = true) @Nullable Instant lastCheckedAt,
      @Schema(description = "다음에 확인할 시각. WATCHING이 아니면 null", nullable = true)
          @Nullable Instant nextCheckAt,
      @Schema(
              description =
                  "가장 최근 회차의 검색(버전은 1). BUYING부터는 GET /searches/{이 값}/versions/1/auto-payment 로 결제 "
                      + "상태를 읽는다. 아직 다시 검색하지 않았으면 null",
              nullable = true)
          @Nullable Long roundSearchId,
      @Schema(description = "아직 끝나지 않았는지. BUYING이면 결제를 시작한 뒤에는 멈추지 못할 수 있다") boolean active,
      Instant createdAt,
      @Schema(nullable = true) @Nullable Instant finishedAt) {

    public static PriceWatchInfo of(PriceWatch w) {
      return new PriceWatchInfo(
          w.getId(),
          w.getStatus(),
          w.getReason(),
          w.getSourceSearchId(),
          w.getSourceVersionNo(),
          w.getDestination(),
          w.getDepartureDate(),
          w.getReturnDate(),
          w.getTarget().amount(),
          w.getTarget().currency(),
          w.getDeadline(),
          w.getSchedule().intervalHours(),
          w.getSchedule().times().stream().map(LocalTime::toString).toList(),
          w.getWaitMinutes(),
          w.isNightPaymentAgreed(),
          w.getRoundCount(),
          w.getLastAmount(),
          w.getLowestAmount(),
          w.getLastCheckedAt(),
          w.getStatus() == PriceWatchStatus.WATCHING ? w.getNextCheckAt() : null,
          w.getRoundSearchId(),
          w.getStatus().active(),
          w.getCreatedAt(),
          w.getFinishedAt());
    }
  }

  @Schema(description = "내 조건부 자동 결제. 최근에 건 것부터")
  public record PriceWatchList(Instant serverTime, List<PriceWatchInfo> priceWatches) {}
}
