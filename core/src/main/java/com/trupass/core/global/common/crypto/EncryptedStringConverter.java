package com.trupass.core.global.common.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * 엔티티 필드를 DB에 암호화해서 넣고 읽을 때 복호화한다. 쓰는 쪽에서 {@code @Convert(converter =
 * EncryptedStringConverter.class)}로 붙인다.
 *
 * <p>Hibernate가 Spring 빈 컨테이너로 만들기 때문에 생성자로 {@link AesGcmCipher}를 받는다.
 */
@Converter
public class EncryptedStringConverter implements AttributeConverter<String, String> {
  private final AesGcmCipher cipher;

  public EncryptedStringConverter(AesGcmCipher cipher) {
    this.cipher = cipher;
  }

  @Override
  public String convertToDatabaseColumn(String attribute) {
    return attribute == null ? null : cipher.encrypt(attribute);
  }

  @Override
  public String convertToEntityAttribute(String dbData) {
    return dbData == null ? null : cipher.decrypt(dbData);
  }
}
