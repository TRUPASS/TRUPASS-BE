package com.trupass.core.domain.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class PaymentMethodReqDTO {
  private PaymentMethodReqDTO() {}

  /**
   * {@code POST /payment-methods}. PG 카드 등록창(빌링 인증)이 성공 주소로 돌려준 값.
   *
   * @param authKey 카드 등록창이 돌려준 인증 키. 한 번만 쓸 수 있다.
   * @param customerKey 카드 등록창을 열 때 쓴 고객 키({@code GET /payment-methods}의 {@code customerKey}).
   */
  public record Register(
      @NotBlank @Size(max = 300) String authKey, @NotBlank @Size(max = 64) String customerKey) {}
}
