package com.trupass.core.domain.autopayment.dto;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentCharge;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class AutoPaymentResDTO {
  private AutoPaymentResDTO() {}

  /** 서명 준비. {@code publicKey}를 startAuthentication()에 그대로 넘긴다. */
  @Schema(name = "AutoPaymentSigningOptions")
  public record SigningOptions(
      String signingRequestId,
      Terms terms,
      @Schema(description = "서명 원문(정규화한 JSON). challenge는 이 원문 UTF-8 바이트의 SHA-256이다")
          String signedPayload,
      StepUpResDTO.RequestOptions publicKey,
      Instant expiresAt) {}

  @Schema(name = "AutoPaymentTerms", description = "서명할 조건. 화면에 그대로 보여 준다")
  public record Terms(
      String flightSentence,
      String staySentence,
      String experienceSentence,
      List<Long> travelerIds,
      @Schema(description = "확정 금액이 이 금액을 넘으면 결제하지 않는다. 결제 권한의 1회 한도다") long maxAmount,
      String currency,
      @Schema(description = "안내 메일을 보낸 뒤 이만큼(분) 멈추지 않으면 결제한다") int waitMinutes) {}

  @Schema(description = "결제할 카드(결제 권한에 연결된 카드)")
  public record AutoPaymentCard(String cardCompany, String cardLast4) {}

  @Schema(description = "검색할 때 켠 자동 결제 한 건")
  public record AutoPaymentInfo(
      Long autoPaymentId,
      Long searchId,
      int versionNo,
      @Schema(
              description =
                  "PREPARING(준비 중, 아직 시간을 세지 않는다) | SCHEDULED(결제할 때까지 세는 중) | PAYING(결제 · 예약 진행) | COMPLETED(예약 "
                      + "확정) | SKIPPED(조건이 안 맞아 결제하지 않음) | CANCELLED(사용자가 멈춤) | FAILED(실패)")
          AutoPaymentStatus status,
      @Schema(description = "SKIPPED · CANCELLED · FAILED의 까닭. 그 밖에는 null", nullable = true)
          @Nullable AutoPaymentReason reason,
      @Schema(
              description =
                  "돈이 어떻게 됐는지. NONE(빠지지 않음) | PENDING(결제하는 중) | PAID(결제함) | REFUNDED(모두 돌려줌) | "
                      + "UNDER_REVIEW(운영자 확인 중)")
          AutoPaymentCharge charge,
      @Schema(description = "결제할 주문. 견적을 받기 전에는 null", nullable = true) @Nullable Long checkoutId,
      @Schema(description = "주문 이름. 견적을 받기 전에는 null", nullable = true) @Nullable String orderName,
      @Schema(description = "확정 금액(판매자 견적). 이 금액으로 결제한다. 견적을 받기 전에는 null", nullable = true)
          @Nullable Long amount,
      @Schema(description = "검색에서 본 금액. 견적을 받기 전에는 null", nullable = true)
          @Nullable Long searchedAmount,
      @Schema(nullable = true) @Nullable String currency,
      @Schema(description = "견적을 받기 전에는 null", nullable = true) @Nullable AutoPaymentCard card,
      @Schema(description = "조합 안내 메일을 보낸 시각. 보내기 전에는 null", nullable = true)
          @Nullable Instant noticeSentAt,
      @Schema(description = "결제 예정 시각(메일을 보낸 시각 + 고른 대기 시간). 보내기 전에는 null", nullable = true)
          @Nullable Instant scheduledAt,
      @Schema(description = "지금 멈출 수 있는지") boolean cancellable,
      @Schema(
              description =
                  "확정 금액이 이 금액을 넘으면 결제하지 않는다. 켤 때 결제 권한의 1회 한도나 조건부 자동 결제의 목표가. 예전 것은 null",
              nullable = true)
          @Nullable Long maxAmount,
      Instant createdAt,
      @Schema(nullable = true) @Nullable Instant finishedAt) {

    public static AutoPaymentInfo of(AutoPayment a) {
      return new AutoPaymentInfo(
          a.getId(),
          a.getSearchId(),
          a.getSearchVersionNo(),
          a.getStatus(),
          a.getReason(),
          a.getCharge(),
          a.getCheckoutId(),
          a.getOrderName(),
          a.getAmount(),
          a.getSearchedAmount(),
          a.getCurrency(),
          a.getCardLast4() == null
              ? null
              : new AutoPaymentCard(a.getCardCompany(), a.getCardLast4()),
          a.getNoticeSentAt(),
          a.getScheduledAt(),
          a.getStatus().waiting(),
          a.getMaxAmount(),
          a.getCreatedAt(),
          a.getFinishedAt());
    }
  }

  @Schema(description = "검색 버전의 자동 결제 상태")
  public record AutoPaymentState(
      @Schema(description = "서버의 현재 시각. 남은 시간은 scheduledAt - serverTime 으로 계산한다")
          Instant serverTime,
      @Schema(description = "자동 결제를 켜지 않은 검색이면 null", nullable = true)
          @Nullable AutoPaymentInfo autoPayment) {}

  @Schema(description = "메일 링크로 멈춘 결과")
  public record CancelledByToken(
      @Schema(description = "CANCELLED(멈췄다) | SKIPPED(이미 결제하지 않고 끝났다)") AutoPaymentStatus status) {}

  @Schema(description = "지금 켤 수 없는 까닭. 켜면 서명 준비가 돌려줄 오류와 같다")
  public record AutoPaymentBlock(
      @Schema(example = "MANDATE404_2") String code,
      @Schema(example = "사용할 수 있는 결제 권한이 없습니다. 결제 권한을 먼저 등록해 주세요.") String message) {

    public static AutoPaymentBlock of(BaseErrorCode error) {
      return new AutoPaymentBlock(error.getCode(), error.getMessage());
    }
  }

  @Schema(description = "내 자동 결제: 켤 수 있는지와 기다리는 것")
  public record MyAutoPayment(
      Instant serverTime,
      @Schema(description = "false면 스위치를 숨긴다. 기능이 꺼져 있거나 이 회원에게 열지 않았다") boolean available,
      @Schema(description = "켤 수 있으면 null", nullable = true) @Nullable AutoPaymentBlock blocked,
      @Schema(description = "기다리거나 결제하는 중인 자동 결제. 없으면 null", nullable = true)
          @Nullable AutoPaymentInfo pending) {}
}
