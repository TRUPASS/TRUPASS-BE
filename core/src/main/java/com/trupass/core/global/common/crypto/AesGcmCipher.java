package com.trupass.core.global.common.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * DB에 넣을 민감한 문자열(결제 토큰 등)을 AES-256-GCM으로 암호화한다. 같은 값도 매번 다른 IV로 암호화하고, 저장된 값이 바뀌면 복호화가 실패한다.
 *
 * <p>저장 형식은 {@code v1:base64(IV 12바이트 + 암호문 + 인증 태그 16바이트)}이다. 앞의 버전은 나중에 키를 바꿀 때 쓴다.
 */
public class AesGcmCipher {
  static final String VERSION_PREFIX = "v1:";
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecretKey key;
  private final SecureRandom random = new SecureRandom();

  /**
   * @param base64Key base64로 인코딩한 32바이트 키. 생성: {@code openssl rand -base64 32}
   */
  public AesGcmCipher(String base64Key) {
    this.key = new SecretKeySpec(decodeKey(base64Key), "AES");
  }

  private static byte[] decodeKey(String base64Key) {
    byte[] bytes;
    try {
      bytes = base64Key == null ? new byte[0] : Base64.getDecoder().decode(base64Key.trim());
    } catch (IllegalArgumentException e) {
      bytes = new byte[0];
    }
    if (bytes.length != KEY_BYTES) {
      throw new IllegalStateException(
          "trupass.crypto.encryption-key(TRUPASS_ENCRYPTION_KEY)는 base64로 인코딩한 32바이트 키여야 합니다. 예: openssl rand -base64 32");
    }
    return bytes;
  }

  public String encrypt(String plaintext) {
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
      byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      byte[] out = ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array();
      return VERSION_PREFIX + Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("암호화에 실패했습니다.", e);
    }
  }

  /** 저장된 값이 바뀌었거나 다른 키로 암호화된 값이면 {@link IllegalStateException}을 던진다. */
  public String decrypt(String stored) {
    if (stored == null || !stored.startsWith(VERSION_PREFIX)) {
      throw new IllegalStateException("암호화된 값의 형식이 올바르지 않습니다.");
    }
    try {
      byte[] in = Base64.getDecoder().decode(stored.substring(VERSION_PREFIX.length()));
      if (in.length <= IV_BYTES) {
        throw new IllegalStateException("암호화된 값의 형식이 올바르지 않습니다.");
      }
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
      byte[] plain = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalStateException("복호화에 실패했습니다.", e);
    }
  }
}
