package com.trupass.core.domain.passkey.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

public final class PasskeyReqDTO {
  private PasskeyReqDTO() {}

  /**
   * {@code POST /passkeys/registration/verify}.
   *
   * @param credential 브라우저의 {@code navigator.credentials.create()} 결과(RegistrationResponseJSON).
   *     FE는 가공하지 않고 그대로 보낸다
   * @param deviceName 패스키를 만든 기기 이름. 앞뒤 공백은 지우고, 비어 있으면 null로 본다. 제어 문자가 있으면 거절한다
   */
  public record RegistrationVerify(
      @Schema(
              type = "object",
              description =
                  "startRegistration() 이 돌려준 RegistrationResponseJSON 그대로. 서버는 id, rawId, type, "
                      + "response.clientDataJSON, response.attestationObject, response.transports, "
                      + "authenticatorAttachment 만 읽는다")
          @NotNull
          JsonNode credential,
      @Schema(
              description = "패스키를 만든 기기 이름(선택). 목록과 권한 증명서에 보여 줄 표시용 값이다. 앞뒤 공백은 지운다",
              example = "Mac · Chrome",
              nullable = true)
          @Size(max = 100, message = "기기 이름은 {max}자까지 쓸 수 있습니다.")
          @Pattern(
              regexp = "[^\\x00-\\x1F\\x7F-\\x9F]*",
              message = "기기 이름에 줄바꿈 같은 제어 문자는 쓸 수 없습니다.")
          @Nullable String deviceName) {

    public RegistrationVerify {
      // strip()은 줄바꿈 · 탭도 지운다. 제어 문자가 있으면 원문을 그대로 두어 @Pattern이 거절하게 한다.
      if (deviceName != null && deviceName.chars().noneMatch(Character::isISOControl)) {
        deviceName = deviceName.isBlank() ? null : deviceName.strip();
      }
    }
  }
}
