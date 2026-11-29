package com.trupass.core.global.config;

import com.trupass.core.global.common.crypto.AesGcmCipher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** DB 필드 암호화 키. 키가 없거나 형식이 틀리면 애플리케이션이 뜨지 않는다. */
@Configuration(proxyBeanMethods = false)
public class CryptoConfig {

  @Bean
  AesGcmCipher aesGcmCipher(TrupassProperties properties) {
    return new AesGcmCipher(properties.crypto().effectiveEncryptionKey());
  }
}
