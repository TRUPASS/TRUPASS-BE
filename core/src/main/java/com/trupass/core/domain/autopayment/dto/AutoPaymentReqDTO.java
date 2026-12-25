package com.trupass.core.domain.autopayment.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AutoPaymentReqDTO {
  private AutoPaymentReqDTO() {}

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
