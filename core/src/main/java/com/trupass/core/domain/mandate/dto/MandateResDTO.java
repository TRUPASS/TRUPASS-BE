package com.trupass.core.domain.mandate.dto;

import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.service.MandateDocument;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class MandateResDTO {
  private MandateResDTO() {}

  /**
   * {@code POST /mandates/signing-options}.
   *
   * @param signingRequestId 결제 권한 등록({@code POST /mandates})에 그대로 보낸다
   * @param document 화면에 보여 줄 권한 증명서
   * @param signedPayload 서명 원문. challenge는 이 원문(UTF-8)의 SHA-256이다
   * @param publicKey FE가 {@code startAuthentication({ optionsJSON })}에 그대로 넘기는 값
   * @param expiresAt 이 서명 요청이 만료되는 시각. 지나면 다시 서명 준비부터 한다
   */
  public record SigningOptions(
      String signingRequestId,
      Document document,
      @Schema(description = "서명 원문(정규화한 JSON). challenge 는 이 원문 UTF-8 바이트의 SHA-256 이다")
          String signedPayload,
      StepUpResDTO.RequestOptions publicKey,
      Instant expiresAt) {}

  /** 권한 증명서. */
  public record Document(
      @Schema(description = "발급 대상 이름(Google 계정 이름, 없으면 닉네임)") String holderName,
      String email,
      String cardCompany,
      @Schema(description = "카드 번호 끝 4자리. PG가 가린 자리는 * 로 온다") String cardLast4,
      @Schema(description = "1회 한도(원)") long perPaymentLimit,
      @Schema(description = "월 누적 한도(원)") long monthlyLimit,
      List<AllowedItem> allowedItems,
      @Schema(description = "유효기간 시작(서명일, 한국 시간)") LocalDate validFrom,
      @Schema(description = "유효기간 끝(그날 포함, 한국 시간)") LocalDate validUntil,
      ApprovalMode approvalMode) {

    public static Document from(MandateDocument document) {
      return new Document(
          document.holderName(),
          document.email(),
          document.cardCompany(),
          document.cardLast4(),
          document.perPaymentLimit(),
          document.monthlyLimit(),
          document.allowedItems(),
          document.validFrom(),
          document.validUntil(),
          document.approvalMode());
    }
  }

  /** {@code POST /mandates}. 등록한 결제 권한. */
  public record Mandate(
      Long mandateId,
      @Schema(description = "화면에 보여 줄 권한 번호. TP-M-{서명한 날 yyMMdd}{id}", example = "TP-M-26111002")
          String mandateNo,
      String holderName,
      PaymentMethod paymentMethod,
      @Schema(description = "1회 한도(원)") long perPaymentLimit,
      @Schema(description = "월 누적 한도(원)") long monthlyLimit,
      boolean allowFlight,
      boolean allowStay,
      boolean allowExperience,
      TermType termType,
      @Schema(description = "유효기간 시작(한국 날짜)") LocalDate validFrom,
      @Schema(description = "유효기간 끝(그날 포함, 한국 날짜)") LocalDate validUntil,
      ApprovalMode approvalMode,
      @Schema(description = "ACTIVE | EXPIRED | REVOKED. 유효기간이 지난 권한은 EXPIRED")
          MandateStatus status,
      Instant signedAt,
      @Schema(description = "폐기 시각. 폐기하지 않았으면 null") @Nullable Instant revokedAt,
      @Schema(
              description =
                  "이번 달(한국 시간)에 승인한 결제 금액의 합(원). 월 한도를 검사하는 값과 같다. 권한을 새로 등록해도 이어서 세고, 취소해 돌려준 "
                      + "돈은 뺀다",
              example = "500000")
          long monthlyUsedAmount) {

    /**
     * @param today 한국 날짜. 유효기간이 지났는지 볼 때 쓴다
     * @param monthlyUsedAmount 이번 달 회원이 승인한 결제 금액의 합(원)
     */
    public static Mandate of(
        com.trupass.core.domain.mandate.entity.Mandate mandate,
        LocalDate today,
        long monthlyUsedAmount) {
      return new Mandate(
          mandate.getId(),
          mandate.mandateNo(),
          mandate.getHolderName(),
          new PaymentMethod(
              mandate.getPaymentMethodId(), mandate.getCardCompany(), mandate.getCardLast4()),
          mandate.getPerPaymentLimit(),
          mandate.getMonthlyLimit(),
          mandate.isAllowFlight(),
          mandate.isAllowStay(),
          mandate.isAllowExperience(),
          mandate.getTermType(),
          mandate.getValidFrom(),
          mandate.getValidUntil(),
          mandate.getApprovalMode(),
          mandate.statusOn(today),
          mandate.getSignedAt(),
          mandate.getRevokedAt(),
          monthlyUsedAmount);
    }
  }

  /**
   * {@code GET /mandates/{mandateId}}. 결제 권한 등록 응답({@link Mandate})과 같은 필드에 {@code
   * passkeyDeviceName} · {@code signedPayload}가 더해진다. 서명 값(assertion)은 내려 주지 않는다.
   */
  public record Certificate(
      Long mandateId,
      @Schema(description = "화면에 보여 줄 권한 번호. TP-M-{서명한 날 yyMMdd}{id}", example = "TP-M-26111002")
          String mandateNo,
      String holderName,
      PaymentMethod paymentMethod,
      @Schema(description = "1회 한도(원)") long perPaymentLimit,
      @Schema(description = "월 누적 한도(원)") long monthlyLimit,
      boolean allowFlight,
      boolean allowStay,
      boolean allowExperience,
      TermType termType,
      @Schema(description = "유효기간 시작(한국 날짜)") LocalDate validFrom,
      @Schema(description = "유효기간 끝(그날 포함, 한국 날짜)") LocalDate validUntil,
      ApprovalMode approvalMode,
      @Schema(description = "ACTIVE | EXPIRED | REVOKED. 유효기간이 지난 권한은 EXPIRED")
          MandateStatus status,
      Instant signedAt,
      @Schema(description = "폐기 시각. 폐기하지 않았으면 null") @Nullable Instant revokedAt,
      @Schema(
              description =
                  "이번 달(한국 시간)에 승인한 결제 금액의 합(원). 월 한도를 검사하는 값과 같다. 권한을 새로 등록해도 이어서 세고, 취소해 돌려준 "
                      + "돈은 뺀다",
              example = "500000")
          long monthlyUsedAmount,
      @Schema(description = "서명에 쓴 패스키를 등록한 기기 이름. 패스키를 지워도 남는다. 등록할 때 이름을 보내지 않았으면 null")
          @Nullable String passkeyDeviceName,
      @Schema(description = "서명한 권한 내용 원문(정규화한 JSON). 서명 준비 응답의 signedPayload 와 같다")
          String signedPayload) {

    public static Certificate of(
        Mandate mandate, @Nullable String passkeyDeviceName, String signedPayload) {
      return new Certificate(
          mandate.mandateId(),
          mandate.mandateNo(),
          mandate.holderName(),
          mandate.paymentMethod(),
          mandate.perPaymentLimit(),
          mandate.monthlyLimit(),
          mandate.allowFlight(),
          mandate.allowStay(),
          mandate.allowExperience(),
          mandate.termType(),
          mandate.validFrom(),
          mandate.validUntil(),
          mandate.approvalMode(),
          mandate.status(),
          mandate.signedAt(),
          mandate.revokedAt(),
          mandate.monthlyUsedAmount(),
          passkeyDeviceName,
          signedPayload);
    }
  }

  /**
   * {@code DELETE /mandates/{mandateId}}.
   *
   * @param status 항상 REVOKED
   * @param revokedAt 폐기한 시각
   */
  public record Revoked(
      Long mandateId,
      @Schema(description = "폐기한 뒤의 상태. 항상 REVOKED", example = "REVOKED") MandateStatus status,
      @Schema(description = "폐기 시각", example = "2026-12-01T02:10:00Z") Instant revokedAt) {

    public static Revoked of(com.trupass.core.domain.mandate.entity.Mandate mandate) {
      return new Revoked(mandate.getId(), mandate.getStatus(), mandate.getRevokedAt());
    }
  }

  /**
   * {@code GET /mandates/me}.
   *
   * @param registered 지금 유효한 결제 권한이 있는지
   * @param mandate 유효한 결제 권한. 없으면(미등록 · 만료 · 폐기) null
   */
  public record Me(
      @Schema(description = "지금 유효한 결제 권한이 있는지", example = "true") boolean registered,
      @Schema(description = "유효한 결제 권한. 없으면(미등록 · 만료 · 폐기) null") @Nullable Mandate mandate) {

    public static Me of(Mandate mandate) {
      return new Me(true, mandate);
    }

    public static Me none() {
      return new Me(false, null);
    }
  }

  /** 결제 권한에 묶인 카드. 서명할 때의 값이다. */
  public record PaymentMethod(
      Long paymentMethodId,
      String cardCompany,
      @Schema(description = "카드 번호 끝 4자리. PG가 가린 자리는 * 로 온다") String cardLast4) {}
}
