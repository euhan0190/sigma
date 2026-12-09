package com.sigma.shared.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** 암호화한 개인정보를 일치 검색하기 위한 HMAC-SHA256 해시({@code *_hash} 컬럼, CL-012). */
@Component
public class PiiHasher {

  private static final String ALGORITHM = "HmacSHA256";
  private static final int MIN_KEY_BYTES = 32;

  private final SecretKeySpec key;

  public PiiHasher(CryptoProperties properties) {
    if (properties.hashKey() == null || properties.hashKey().isBlank()) {
      throw new IllegalArgumentException("sigma.crypto.hash-key 설정이 필요합니다");
    }
    byte[] raw = Base64.getDecoder().decode(properties.hashKey());
    if (raw.length < MIN_KEY_BYTES) {
      throw new IllegalArgumentException("sigma.crypto.hash-key는 32바이트 이상이어야 합니다");
    }
    this.key = new SecretKeySpec(raw, ALGORITHM);
  }

  /** 휴대폰 번호는 숫자만 남겨 해시한다. {@code 010-1234-5678}과 {@code 01012345678}은 같은 값이다. */
  public String hashPhone(String phone) {
    return phone == null ? null : hash(digitsOnly(phone));
  }

  public String hash(String value) {
    if (value == null) {
      return null;
    }
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(key);
      return HexFormat.of().formatHex(mac.doFinal(value.strip().getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("해시 계산에 실패했습니다", ex);
    }
  }

  static String digitsOnly(String value) {
    return value.replaceAll("\\D", "");
  }
}
