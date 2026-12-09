package com.sigma.shared.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PiiCipherTest {

  private static final String KEY_V1 = randomKey();
  private static final String KEY_V2 = randomKey();

  private final PiiCipher cipher = new PiiCipher(properties(Map.of(1, KEY_V1), 1));

  @Test
  @DisplayName("암호화한 값을 다시 복호화하면 원문이 나온다")
  void roundTrip() {
    byte[] encrypted = cipher.encrypt("010-1234-5678");
    assertThat(cipher.decrypt(encrypted)).isEqualTo("010-1234-5678");
  }

  @Test
  @DisplayName("같은 원문도 매번 다른 암호문이 된다 (IV 무작위)")
  void sameInputProducesDifferentCiphertext() {
    assertThat(cipher.encrypt("홍길동")).isNotEqualTo(cipher.encrypt("홍길동"));
  }

  @Test
  @DisplayName("null은 null로 통과한다")
  void passesNullThrough() {
    assertThat(cipher.encrypt(null)).isNull();
    assertThat(cipher.decrypt(null)).isNull();
  }

  @Test
  @DisplayName("암호문을 한 바이트라도 바꾸면 복호화에 실패한다 (GCM 인증)")
  void detectsTampering() {
    byte[] encrypted = cipher.encrypt("2012-05-17");
    encrypted[encrypted.length - 1] ^= 0x01;
    assertThatThrownBy(() -> cipher.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("키 버전 바이트를 바꾸면 복호화에 실패한다 (AAD)")
  void keyVersionIsAuthenticated() {
    var both = new PiiCipher(properties(Map.of(1, KEY_V1, 2, KEY_V1), 1));
    byte[] encrypted = both.encrypt("010-1234-5678");
    encrypted[0] = 2;
    assertThatThrownBy(() -> both.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("키를 교체해도 이전 버전 키로 암호화한 값을 읽을 수 있고, 재암호화 대상으로 표시된다")
  void supportsKeyRotation() {
    byte[] oldValue = cipher.encrypt("010-1234-5678");
    var rotated = new PiiCipher(properties(Map.of(1, KEY_V1, 2, KEY_V2), 2));

    assertThat(rotated.decrypt(oldValue)).isEqualTo("010-1234-5678");
    assertThat(rotated.needsReEncryption(oldValue)).isTrue();
    assertThat(rotated.needsReEncryption(rotated.encrypt("x"))).isFalse();
  }

  @Test
  @DisplayName("키 길이가 32바이트가 아니거나 현재 버전 키가 없으면 시작하지 않는다")
  void rejectsInvalidConfiguration() {
    String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
    assertThatThrownBy(() -> new PiiCipher(properties(Map.of(1, shortKey), 1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PiiCipher(properties(Map.of(1, KEY_V1), 2)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static CryptoProperties properties(Map<Integer, String> keys, int current) {
    return new CryptoProperties(keys, current, randomKey());
  }

  private static String randomKey() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }
}
