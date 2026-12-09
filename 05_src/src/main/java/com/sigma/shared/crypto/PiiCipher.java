package com.sigma.shared.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * 개인정보 컬럼({@code *_enc}) 암복호화. AES-256-GCM.
 *
 * <p>저장 형식: {@code [키 버전 1바이트][IV 12바이트][암호문 + 인증 태그 16바이트]}. 키 버전을 함께 저장하므로 키를 교체한 뒤에도 이전 데이터를 읽을
 * 수 있고, {@link #needsReEncryption(byte[])}로 재암호화 대상을 찾는다. 키 버전은 AAD로 묶여 있어 버전 바이트를 바꾸면 복호화가 실패한다.
 */
@Component
public class PiiCipher {

  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final Map<Integer, SecretKey> keys;
  private final int currentVersion;
  private final SecureRandom random = new SecureRandom();

  public PiiCipher(CryptoProperties properties) {
    if (properties.piiKeys() == null || properties.piiKeys().isEmpty()) {
      throw new IllegalArgumentException("sigma.crypto.pii-keys 설정이 필요합니다");
    }
    Map<Integer, SecretKey> loaded = new HashMap<>();
    properties
        .piiKeys()
        .forEach(
            (version, encoded) -> {
              if (version < 1 || version > 255) {
                throw new IllegalArgumentException("키 버전은 1~255여야 합니다: " + version);
              }
              byte[] raw = Base64.getDecoder().decode(encoded);
              if (raw.length != KEY_BYTES) {
                throw new IllegalArgumentException("PII 키는 32바이트여야 합니다: 버전 " + version);
              }
              loaded.put(version, new SecretKeySpec(raw, "AES"));
            });
    if (!loaded.containsKey(properties.currentKeyVersion())) {
      throw new IllegalArgumentException("현재 키 버전의 키가 없습니다: " + properties.currentKeyVersion());
    }
    this.keys = Map.copyOf(loaded);
    this.currentVersion = properties.currentKeyVersion();
  }

  public byte[] encrypt(String plain) {
    if (plain == null) {
      return null;
    }
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(
          Cipher.ENCRYPT_MODE, keys.get(currentVersion), new GCMParameterSpec(TAG_BITS, iv));
      cipher.updateAAD(new byte[] {(byte) currentVersion});
      byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.allocate(1 + IV_BYTES + encrypted.length)
          .put((byte) currentVersion)
          .put(iv)
          .put(encrypted)
          .array();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("개인정보 암호화에 실패했습니다", ex);
    }
  }

  public String decrypt(byte[] stored) {
    if (stored == null) {
      return null;
    }
    if (stored.length < 1 + IV_BYTES + TAG_BITS / 8) {
      throw new IllegalStateException("암호문 형식이 올바르지 않습니다");
    }
    int version = Byte.toUnsignedInt(stored[0]);
    SecretKey key = keys.get(version);
    if (key == null) {
      throw new IllegalStateException("암호화 키 버전을 찾을 수 없습니다: " + version);
    }
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, stored, 1, IV_BYTES));
      cipher.updateAAD(new byte[] {stored[0]});
      byte[] plain = cipher.doFinal(stored, 1 + IV_BYTES, stored.length - 1 - IV_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("개인정보 복호화에 실패했습니다", ex);
    }
  }

  /** 현재 버전이 아닌 키로 암호화된 값인지. 키 교체 후 재암호화 배치에서 사용한다. */
  public boolean needsReEncryption(byte[] stored) {
    return stored != null && Byte.toUnsignedInt(stored[0]) != currentVersion;
  }
}
