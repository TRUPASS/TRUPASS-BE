package com.trupass.core.domain.passkey.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public final class StepUpResDTO {
  private StepUpResDTO() {}

  /**
   * {@code POST /step-up/options}.
   *
   * @param publicKey FE가 {@code startAuthentication({ optionsJSON })}에 그대로 넘기는 값. 이 안에는 null을 내지
   *     않는다(브라우저가 TypeError를 낸다)
   * @param expiresIn challenge 수명(초)
   */
  public record Options(RequestOptions publicKey, long expiresIn) {}

  /** WebAuthn PublicKeyCredentialRequestOptionsJSON 중 쓰는 필드. 이진 값은 패딩 없는 base64url이다. */
  public record RequestOptions(
      String challenge,
      long timeout,
      String rpId,
      @Schema(description = "이 재확인에 쓸 수 있는 패스키. PASSKEY_DELETE 면 그 삭제를 승인할 수 있는 패스키만 담는다")
          List<PasskeyResDTO.CredentialDescriptor> allowCredentials,
      String userVerification) {}

  /**
   * {@code POST /step-up/verify}.
   *
   * @param stepUpToken 민감 요청의 {@code X-Step-Up-Token} 헤더에 넣는 값(43자). 한 번만 쓸 수 있다
   * @param expiresIn 토큰 수명(초)
   */
  public record Token(String stepUpToken, long expiresIn) {}
}
