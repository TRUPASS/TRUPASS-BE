package com.trupass.core.domain.passkey.dto;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

public final class StepUpReqDTO {
  private StepUpReqDTO() {}

  /**
   * {@code POST /step-up/options}.
   *
   * @param action 재확인하려는 동작
   * @param targetId 동작 대상의 id(경로 id의 십진 표기). 대상이 없는 동작이면 키를 빼거나 null
   */
  public record Options(
      @NotNull StepUpAction action,
      @Schema(
              description =
                  "PAYMENT_METHOD_DELETE 는 paymentMethodId, PASSKEY_DELETE 는 passkeyId, CHECKOUT_APPROVE · "
                      + "BOOKING_CANCEL 은 checkoutId, PRICE_WATCH_REGISTER 는 searchId 의 십진 표기. "
                      + "그 밖의 action 에서는 보내지 않는다",
              nullable = true)
          @Nullable
          @Pattern(regexp = "^[1-9][0-9]{0,18}$")
          String targetId) {}

  /**
   * {@code POST /step-up/verify}.
   *
   * @param credential 브라우저의 {@code navigator.credentials.get()} 결과(AuthenticationResponseJSON). FE는
   *     가공하지 않고 그대로 보낸다
   */
  public record Verify(
      @Schema(
              type = "object",
              description =
                  "startAuthentication() 이 돌려준 AuthenticationResponseJSON 그대로. 서버는 id, rawId, type, "
                      + "response.clientDataJSON, response.authenticatorData, response.signature, "
                      + "response.userHandle, authenticatorAttachment 만 읽는다")
          @NotNull
          JsonNode credential) {}
}
