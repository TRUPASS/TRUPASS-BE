package com.trupass.core.domain.passkey.client.dto;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** {@code WebAuthnVerifier}가 주고받는 값. 이진 값은 모두 패딩 없는 base64url 문자열이다. */
public final class WebAuthnClientDTO {
  private WebAuthnClientDTO() {}

  /**
   * 검증을 통과한 등록 응답에서 저장할 값.
   *
   * @param credentialId 라이브러리가 해석한 credential id 바이트를 다시 인코딩한 값
   * @param attestedCredentialData aaguid + credential id + COSE 공개키
   * @param uvInitialized 등록 때 사용자 확인(UV)을 했는가
   * @param backupEligible 다른 기기로 동기화될 수 있는 패스키인가(BE)
   * @param backedUp 지금 동기화돼 있는가(BS)
   */
  public record RegisteredCredential(
      String credentialId,
      String attestedCredentialData,
      long signCount,
      boolean uvInitialized,
      boolean backupEligible,
      boolean backedUp,
      List<String> transports) {}

  /** 인증 응답을 확인할 때 넘기는 저장값. */
  public record StoredCredential(
      String attestedCredentialData,
      long signCount,
      boolean uvInitialized,
      boolean backupEligible,
      boolean backedUp,
      List<String> transports) {}

  /**
   * 검증을 통과한 인증 응답.
   *
   * @param signCount 인증기가 보낸 새 서명 횟수
   * @param backedUp 지금 동기화돼 있는가(BS)
   * @param userHandle 응답에 들어 있던 user handle. 없으면 null
   */
  public record AssertionResult(long signCount, boolean backedUp, @Nullable String userHandle) {}
}
