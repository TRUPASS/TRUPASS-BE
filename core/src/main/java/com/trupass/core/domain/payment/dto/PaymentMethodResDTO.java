package com.trupass.core.domain.payment.dto;

import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.CardType;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class PaymentMethodResDTO {
  private PaymentMethodResDTO() {}

  /** 등록한 카드 한 건. 결제 토큰(billing key)은 넣지 않는다. */
  public record PaymentMethodInfo(
      Long paymentMethodId,
      @Schema(description = "카드사") String cardCompany,
      @Schema(description = "카드 종류: CREDIT(신용), CHECK(체크)") CardType cardType,
      @Schema(description = "카드 번호 끝 4자리") String cardLast4,
      @Schema(description = "유효기간 월. PG가 주지 않으면 null") Integer expiryMonth,
      @Schema(description = "유효기간 연(4자리). PG가 주지 않으면 null") Integer expiryYear,
      PaymentMethodStatus status,
      @Schema(description = "유효한 결제 권한에 묶여 있는지") boolean linkedToMandate,
      Instant createdAt) {

    public static PaymentMethodInfo of(PaymentMethod paymentMethod, boolean linkedToMandate) {
      return new PaymentMethodInfo(
          paymentMethod.getId(),
          paymentMethod.getCardCompany(),
          paymentMethod.getCardType(),
          paymentMethod.getCardLast4(),
          paymentMethod.getExpiryMonth(),
          paymentMethod.getExpiryYear(),
          paymentMethod.getStatus(),
          linkedToMandate,
          paymentMethod.getCreatedAt());
    }
  }

  /**
   * {@code GET /payment-methods}. 등록한 카드 목록과 카드 등록창을 열 때 쓰는 고객 키.
   *
   * @param paymentMethods 삭제한 카드는 빼고 최근 등록 순. 없으면 빈 배열.
   */
  public record PaymentMethods(
      @Schema(description = "PG 카드 등록창에 넘기는 고객 키. 등록 요청에 다시 보낸다") String customerKey,
      List<PaymentMethodInfo> paymentMethods) {}
}
