package com.trupass.core.domain.passkey.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public final class PasskeyReqDTO {
  private PasskeyReqDTO() {}

  /**
   * {@code POST /passkeys/registration/verify}.
   *
   * @param credential 브라우저의 {@code navigator.credentials.create()} 결과(RegistrationResponseJSON).
   *     FE는 가공하지 않고 그대로 보낸다
   */
  public record RegistrationVerify(
      @Schema(
              type = "object",
              description =
                  "startRegistration() 이 돌려준 RegistrationResponseJSON 그대로. 서버는 id, rawId, type, "
                      + "response.clientDataJSON, response.attestationObject, response.transports, "
                      + "authenticatorAttachment 만 읽는다")
          @NotNull
          JsonNode credential) {}
}
