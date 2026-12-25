package com.trupass.core.domain.autopayment.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** 메일 링크로 자동 결제를 멈추는 토큰. 난수 32바이트의 base64url(43자)이다. 원문은 메일에만 넣고 DB에는 해시만 둔다. */
record CancelToken(String value) {
  private static final SecureRandom RANDOM = new SecureRandom();

  static CancelToken issue() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return new CancelToken(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
  }

  /** SHA-256(hex). */
  String hash() {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  /** 토큰이 로그에 남지 않게 한다. */
  @Override
  public String toString() {
    return "CancelToken[]";
  }
}
