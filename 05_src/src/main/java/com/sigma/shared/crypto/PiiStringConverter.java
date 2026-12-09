package com.sigma.shared.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.stereotype.Component;

/**
 * JPA 엔티티의 개인정보 문자열을 {@code bytea} 컬럼에 암호화해 저장한다.
 *
 * <pre>{@code
 * @Convert(converter = PiiStringConverter.class)
 * @Column(name = "phone_enc")
 * private String phone;
 * }</pre>
 */
@Component
@Converter
public class PiiStringConverter implements AttributeConverter<String, byte[]> {

  private final PiiCipher cipher;

  public PiiStringConverter(PiiCipher cipher) {
    this.cipher = cipher;
  }

  @Override
  public byte[] convertToDatabaseColumn(String attribute) {
    return cipher.encrypt(attribute);
  }

  @Override
  public String convertToEntityAttribute(byte[] dbData) {
    return cipher.decrypt(dbData);
  }
}
