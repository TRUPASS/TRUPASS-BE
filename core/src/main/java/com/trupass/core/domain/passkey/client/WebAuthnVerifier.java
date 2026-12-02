package com.trupass.core.domain.passkey.client;

import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;

/**
 * 브라우저가 돌려준 WebAuthn 등록 · 인증 응답을 검증한다. 라이브러리 타입은 이 인터페이스 밖으로 나오지 않는다.
 *
 * <p>challenge를 부르는 쪽이 바이트로 넘긴다. 난수뿐 아니라 임의의 바이트(예: 결제 권한 내용의 해시)를 challenge로 쓸 수 있다.
 */
public interface WebAuthnVerifier {

  /**
   * 등록 응답을 검증한다. challenge · origin · RP ID · 사용자 확인(UV)을 본다.
   *
   * @param credentialJson 브라우저의 PublicKeyCredential(JSON)
   * @param challenge 서버가 내려 준 challenge 바이트
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 검증에 실패하면 {@code
   *     PASSKEY400_2}
   */
  WebAuthnClientDTO.RegisteredCredential verifyRegistration(
      String credentialJson, byte[] challenge);

  /**
   * 인증 응답을 검증한다. 서명 · challenge · origin · RP ID · 사용자 확인(UV) · 서명 횟수를 본다.
   *
   * @param stored 이 credential로 저장해 둔 값
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 요청 쪽 문제면 {@code
   *     PASSKEY400_2}
   * @throws IllegalStateException 저장된 자격 증명을 되살리지 못했을 때(서버 데이터 문제, 500)
   */
  WebAuthnClientDTO.AssertionResult verifyAssertion(
      String credentialJson, byte[] challenge, WebAuthnClientDTO.StoredCredential stored);

  /**
   * 인증 응답 JSON에서 credential id만 꺼낸다(검증 전에 저장된 패스키를 찾는 데 쓴다).
   *
   * @return base64url로 다시 인코딩한 credential id
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 꺼내지 못하면 {@code
   *     PASSKEY400_2}
   */
  String credentialIdOf(String assertionJson);
}
