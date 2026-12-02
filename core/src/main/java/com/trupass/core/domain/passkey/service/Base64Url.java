package com.trupass.core.domain.passkey.service;

import java.security.SecureRandom;
import java.util.Base64;

/** 패딩 없는 base64url. WebAuthn의 이진 값(challenge · user handle · credential id)을 문자열로 주고받는 형식이다. */
final class Base64Url {
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
  private static final SecureRandom RANDOM = new SecureRandom();

  private Base64Url() {}

  static String encode(byte[] bytes) {
    return ENCODER.encodeToString(bytes);
  }

  /**
   * @throws IllegalArgumentException base64url이 아닐 때
   */
  static byte[] decode(String text) {
    return DECODER.decode(text);
  }

  /** 난수 32바이트를 base64url로(43자). challenge · user handle · 재확인 토큰에 쓴다. */
  static String random32() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return encode(bytes);
  }
}
