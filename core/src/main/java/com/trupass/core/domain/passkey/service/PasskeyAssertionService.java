package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.passkey.repository.PasskeyResetRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 패스키 서명(assertion) 검증. 재확인(step-up)과 결제 권한 서명이 같이 쓴다. challenge 를 어디에 저장하고 언제 소모할지는 부르는 쪽이 정한다.
 *
 * <p>쓰는 순서: {@link #assertionJson}으로 형식을 먼저 확인하고(형식이 틀리면 challenge 를 소모하지 않는다) → 부르는 쪽이 challenge 를
 * 꺼내고 → {@link #verify}로 서명을 확인한다.
 *
 * <p>credential JSON · challenge 는 로그에 남기지 않는다.
 */
@Service
public class PasskeyAssertionService {
  private static final Logger log = LoggerFactory.getLogger(PasskeyAssertionService.class);

  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final PasskeyResetRepository passkeyResetRepository;
  private final WebAuthnVerifier webAuthnVerifier;
  private final Clock clock;

  public PasskeyAssertionService(
      PasskeyCredentialRepository passkeyCredentialRepository,
      PasskeyResetRepository passkeyResetRepository,
      WebAuthnVerifier webAuthnVerifier,
      Clock clock) {
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.passkeyResetRepository = passkeyResetRepository;
    this.webAuthnVerifier = webAuthnVerifier;
    this.clock = clock;
  }

  /**
   * 검증된 서명.
   *
   * @param passkeyId 서명에 쓴 패스키
   * @param assertionJson 검증한 credential JSON(필요한 필드만 다시 만든 것). 서명 값을 보관할 때 쓴다
   * @param attestedCredentialData 서명을 확인한 공개키 자료(aaguid + credential id + COSE 공개키). 비밀값이 아니다. 패스키를
   *     지운 뒤에도 서명을 다시 검증할 수 있게 서명 값과 함께 보관할 때 쓴다
   * @param deviceName 패스키를 등록한 기기 이름(표시용). 모르면 null
   */
  public record Verified(
      long passkeyId,
      String assertionJson,
      String attestedCredentialData,
      @Nullable String deviceName) {}

  /** 브라우저가 보낸 credential 의 형식을 확인하고 검증에 필요한 필드만 담은 JSON 으로 다시 만든다. 형식이 틀리면 PASSKEY400_2. */
  public String assertionJson(@Nullable JsonNode credential) {
    return CredentialJson.assertion(credential);
  }

  /**
   * 이 사용자의 패스키로 이 challenge 에 서명했는지 확인하고, 서명이 유효하면 패스키 사용 기록(sign count · 마지막 사용 시각)을 남긴다.
   *
   * <p>없는 credential 과 남의 credential 을 구분해 알리지 않는다. 실패하면 PASSKEY400_2.
   *
   * @param assertionJson {@link #assertionJson}이 돌려준 값
   * @param challenge 서버가 정한 challenge 원래 바이트
   */
  public Verified verify(Long userId, String assertionJson, byte[] challenge) {
    String credentialId = webAuthnVerifier.credentialIdOf(assertionJson);
    PasskeyCredential passkey =
        passkeyCredentialRepository
            .findByCredentialId(credentialId)
            .filter(found -> found.getUserId().equals(userId))
            .orElseThrow(() -> {
              log.warn("패스키 서명 검증 실패: 이 사용자의 패스키가 아닌 credential 이다. userId={}", userId);
              return new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
            });

    WebAuthnClientDTO.AssertionResult result;
    try {
      result =
          webAuthnVerifier.verifyAssertion(
              assertionJson,
              challenge,
              new WebAuthnClientDTO.StoredCredential(
                  passkey.getAttestedCredentialData(),
                  passkey.getSignCount(),
                  passkey.isUvInitialized(),
                  passkey.isBackupEligible(),
                  passkey.isBackedUp(),
                  passkey.getTransports()));
    } catch (GeneralException e) {
      log.warn("패스키 서명 검증 실패. userId={}, passkeyId={}", userId, passkey.getId());
      throw e;
    }
    if (result.userHandle() != null && !result.userHandle().equals(passkey.getUserHandle())) {
      log.warn(
          "패스키 서명 검증 실패: user handle 이 저장된 값과 다르다. userId={}, passkeyId={}",
          userId,
          passkey.getId());
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }

    // 서명은 유효했다. 부르는 쪽에서 뒤에 거절하더라도 사용 기록은 남긴다.
    passkeyCredentialRepository.recordUse(
        passkey.getId(), result.signCount(), result.backedUp(), clock.instant());
    // 패스키를 쓸 수 있으니 잃어버린 것이 아니다. 기다리던 초기화 요청이 있으면 취소한다.
    if (passkeyResetRepository.cancelOpen(userId, "PASSKEY_USED", clock.instant()) > 0) {
      log.warn("패스키를 사용해 초기화 요청을 취소했다. userId={}, passkeyId={}", userId, passkey.getId());
    }
    return new Verified(
        passkey.getId(),
        assertionJson,
        passkey.getAttestedCredentialData(),
        passkey.getDeviceName());
  }
}
