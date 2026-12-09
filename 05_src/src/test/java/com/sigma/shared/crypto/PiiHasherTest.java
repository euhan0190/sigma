package com.sigma.shared.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PiiHasherTest {

  private final PiiHasher hasher = hasherWithKeyByte((byte) 7);

  @Test
  @DisplayName("휴대폰 번호는 형식과 관계없이 같은 해시가 된다")
  void normalizesPhoneNumbers() {
    assertThat(hasher.hashPhone("010-1234-5678"))
        .isEqualTo(hasher.hashPhone("01012345678"))
        .isEqualTo(hasher.hashPhone(" 010 1234 5678 "))
        .hasSize(64);
  }

  @Test
  @DisplayName("다른 번호는 다른 해시가 된다")
  void differentInputsDiffer() {
    assertThat(hasher.hashPhone("010-1234-5678")).isNotEqualTo(hasher.hashPhone("010-1234-5679"));
  }

  @Test
  @DisplayName("키가 다르면 해시가 달라 키 없이는 대조할 수 없다")
  void dependsOnKey() {
    assertThat(hasherWithKeyByte((byte) 8).hashPhone("01012345678"))
        .isNotEqualTo(hasher.hashPhone("01012345678"));
  }

  private static PiiHasher hasherWithKeyByte(byte fill) {
    byte[] key = new byte[32];
    java.util.Arrays.fill(key, fill);
    String encoded = Base64.getEncoder().encodeToString(key);
    return new PiiHasher(new CryptoProperties(Map.of(1, encoded), 1, encoded));
  }
}
