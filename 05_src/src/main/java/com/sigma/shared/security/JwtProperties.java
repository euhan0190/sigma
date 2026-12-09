package com.sigma.shared.security;

import java.util.Base64;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 서명 키 (HS256).
 *
 * @param secret Base64로 인코딩한 32바이트 이상의 비밀 키
 */
@ConfigurationProperties("sigma.security.jwt")
public record JwtProperties(String secret) {

  private static final int MIN_KEY_BYTES = 32;

  public JwtProperties {
    if (secret == null || secret.isBlank()) {
      throw new IllegalArgumentException("sigma.security.jwt.secret 설정이 필요합니다");
    }
    if (Base64.getDecoder().decode(secret).length < MIN_KEY_BYTES) {
      throw new IllegalArgumentException("sigma.security.jwt.secret은 32바이트 이상이어야 합니다");
    }
  }

  public byte[] secretBytes() {
    return Base64.getDecoder().decode(secret);
  }
}
