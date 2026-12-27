package com.trupass.core.domain.passkey.dto;

import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class PasskeyResDTO {
  private PasskeyResDTO() {}

  /** 패스키 한 건. 공개키와 credential id는 넣지 않는다. */
  public record Item(
      Long passkeyId,
      @Schema(description = "패스키를 등록한 기기 이름. 등록할 때 보내지 않았으면 null", nullable = true)
          @Nullable String deviceName,
      @Schema(description = "등록 시각") Instant createdAt,
      @Schema(description = "마지막으로 본인 재확인에 쓴 시각. 쓴 적이 없으면 null(키는 항상 있다)", nullable = true)
          @Nullable Instant lastUsedAt,
      @Schema(description = "usb, nfc, ble, smart-card, hybrid, internal 의 부분집합. 모르면 빈 배열")
          List<String> transports,
      @Schema(description = "다른 기기와 동기화되는 패스키인지") boolean backedUp) {

    public static Item of(PasskeyCredential passkey) {
      return new Item(
          passkey.getId(),
          passkey.getDeviceName(),
          passkey.getCreatedAt(),
          passkey.getLastUsedAt(),
          passkey.getTransports(),
          passkey.isBackedUp());
    }
  }

  /**
   * {@code GET /passkeys}.
   *
   * @param passkeys 등록 순(id 오름차순). 없으면 빈 배열
   */
  public record Passkeys(List<Item> passkeys) {}

  /**
   * {@code POST /passkeys/registration/options}.
   *
   * @param publicKey FE가 {@code startRegistration({ optionsJSON })}에 그대로 넘기는 값. 이 안에는 null을 내지
   *     않는다(브라우저가 TypeError를 낸다)
   * @param expiresIn challenge 수명(초)
   */
  public record RegistrationOptions(CreationOptions publicKey, long expiresIn) {}

  /** WebAuthn PublicKeyCredentialCreationOptionsJSON 중 쓰는 필드. 이진 값은 패딩 없는 base64url이다. */
  public record CreationOptions(
      RelyingParty rp,
      UserEntity user,
      String challenge,
      List<CredentialParameter> pubKeyCredParams,
      long timeout,
      @Schema(description = "이미 등록한 패스키. 같은 인증기를 두 번 등록하지 않게 한다. 없으면 빈 배열")
          List<CredentialDescriptor> excludeCredentials,
      AuthenticatorSelection authenticatorSelection,
      String attestation) {}

  public record RelyingParty(String id, String name) {}

  /**
   * @param id user handle(난수 32바이트의 base64url). 한 사용자의 모든 패스키가 같은 값을 쓴다
   * @param name 계정 이메일
   * @param displayName 닉네임 → 이름 → 이메일 순으로 처음 있는 값
   */
  public record UserEntity(String id, String name, String displayName) {}

  public record CredentialParameter(String type, int alg) {}

  /**
   * @param type 항상 {@code public-key}
   * @param id credential id(base64url)
   * @param transports 항상 배열(모르면 빈 배열)
   */
  public record CredentialDescriptor(String type, String id, List<String> transports) {

    public static CredentialDescriptor of(PasskeyCredential passkey) {
      return new CredentialDescriptor(
          "public-key", passkey.getCredentialId(), passkey.getTransports());
    }
  }

  public record AuthenticatorSelection(
      String residentKey, boolean requireResidentKey, String userVerification) {}

  /** 패스키 초기화 요청의 상태. */
  public enum ResetStatus {
    /** 요청이 없다(취소했거나 기한이 지난 것도 여기다) */
    NONE,
    /** 기다리는 중 */
    WAITING,
    /** 지금 초기화할 수 있다 */
    READY
  }

  @Schema(description = "패스키 초기화 상태. 요청이 없으면 시각은 모두 null 이다")
  public record Reset(
      @Schema(description = "이 서버에서 초기화를 요청할 수 있는가. false 면 버튼을 숨긴다") boolean available,
      ResetStatus status,
      @Nullable Instant requestedAt,
      @Schema(description = "이때부터 초기화할 수 있다", nullable = true) @Nullable Instant availableAt,
      @Schema(description = "이때까지 끝내지 않으면 요청이 사라진다", nullable = true)
          @Nullable Instant expiresAt) {}
}
