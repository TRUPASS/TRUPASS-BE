package com.trupass.core.global.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class AesGcmCipherTest {
  private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
  private static final String OTHER_KEY =
      Base64.getEncoder().encodeToString("another-32-byte-test-key-1234567".getBytes());

  private final AesGcmCipher cipher = new AesGcmCipher(KEY);

  @Test
  void 암호화한_값을_복호화하면_원래_값이_나온다() {
    String stored = cipher.encrypt("mock_bk_123");

    assertThat(stored).startsWith("v1:").doesNotContain("mock_bk_123");
    assertThat(cipher.decrypt(stored)).isEqualTo("mock_bk_123");
  }

  @Test
  void 같은_값도_매번_다르게_암호화한다() {
    assertThat(cipher.encrypt("mock_bk_123")).isNotEqualTo(cipher.encrypt("mock_bk_123"));
  }

  @Test
  void 저장된_값이_바뀌면_복호화하지_않는다() {
    String stored = cipher.encrypt("mock_bk_123");
    char[] chars = stored.toCharArray();
    int last = chars.length - 2;
    chars[last] = chars[last] == 'A' ? 'B' : 'A';

    assertThatThrownBy(() -> cipher.decrypt(new String(chars)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 다른_키로_암호화한_값은_복호화하지_않는다() {
    String stored = new AesGcmCipher(OTHER_KEY).encrypt("mock_bk_123");

    assertThatThrownBy(() -> cipher.decrypt(stored)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 키가_없거나_32바이트가_아니면_거부한다() {
    assertThatThrownBy(() -> new AesGcmCipher(null)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new AesGcmCipher("")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new AesGcmCipher("not-base64!"))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new AesGcmCipher(Base64.getEncoder().encodeToString(new byte[16])))
        .isInstanceOf(IllegalStateException.class);
  }
}
