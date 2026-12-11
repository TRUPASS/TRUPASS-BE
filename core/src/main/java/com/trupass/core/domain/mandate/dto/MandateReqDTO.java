package com.trupass.core.domain.mandate.dto;

import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

public final class MandateReqDTO {
  private MandateReqDTO() {}

  /**
   * {@code POST /mandates/signing-options}. 결제 권한 등록 폼의 값.
   *
   * <p>한도 · 허용 항목 · 유효기간 입력 규칙은 여기서 본다. 유효기간 끝이 오늘부터 1년 이내인지는 오늘 날짜가 필요해서 service가 본다.
   *
   * @param paymentMethodId 권한에 묶을 결제수단. 이 카드로만 결제된다
   * @param perPaymentLimit 1회 결제 한도(원)
   * @param monthlyLimit 월 누적 한도(원). 1회 한도 이상
   * @param validUntil {@code CUSTOM}일 때만 보낸다
   */
  public record SigningOptions(
      @NotNull Long paymentMethodId,
      @NotNull @Positive Long perPaymentLimit,
      @NotNull @Positive Long monthlyLimit,
      @NotNull Boolean allowFlight,
      @NotNull Boolean allowStay,
      @NotNull Boolean allowExperience,
      @NotNull TermType termType,
      @Schema(description = "유효기간 끝. termType 이 CUSTOM 일 때만 보낸다. 오늘부터 1년 이내")
          @Nullable LocalDate validUntil,
      @NotNull ApprovalMode approvalMode) {

    @Schema(hidden = true)
    @AssertTrue(message = "월 한도는 1회 한도 이상이어야 합니다.")
    public boolean isMonthlyLimitAtLeastPerPaymentLimit() {
      return perPaymentLimit == null || monthlyLimit == null || monthlyLimit >= perPaymentLimit;
    }

    @Schema(hidden = true)
    @AssertTrue(message = "허용 항목을 하나 이상 골라 주세요.")
    public boolean isAnyItemAllowed() {
      return Boolean.TRUE.equals(allowFlight)
          || Boolean.TRUE.equals(allowStay)
          || Boolean.TRUE.equals(allowExperience);
    }

    @Schema(hidden = true)
    @AssertTrue(message = "유효기간을 직접 입력할 때만 validUntil 을 보내 주세요.")
    public boolean isValidUntilOnlyForCustom() {
      if (termType == null) {
        return true;
      }
      return (termType == TermType.CUSTOM) == (validUntil != null);
    }
  }

  /**
   * {@code POST /mandates}.
   *
   * @param signingRequestId 서명 준비({@code POST /mandates/signing-options})가 준 값
   * @param credential 브라우저의 {@code navigator.credentials.get()} 결과(AuthenticationResponseJSON). FE는
   *     가공하지 않고 그대로 보낸다
   */
  public record Register(
      @NotBlank @Size(max = 64) String signingRequestId,
      @Schema(
              type = "object",
              description =
                  "startAuthentication() 이 돌려준 AuthenticationResponseJSON 그대로. 서버는 id, rawId, type, "
                      + "response.clientDataJSON, response.authenticatorData, response.signature, "
                      + "response.userHandle, authenticatorAttachment 만 읽는다")
          @NotNull
          JsonNode credential) {}
}
