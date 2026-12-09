package com.sigma.shared.crypto;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 개인정보 암호화 키 (CL-012). 운영 환경은 KMS 등 비밀 관리 서비스에서 주입한다.
 *
 * @param piiKeys 버전별 AES-256 키 (Base64, 32바이트). 키를 교체해도 이전 버전 키로 기존 데이터를 복호화할 수 있도록 남겨 둔다.
 * @param currentKeyVersion 새로 암호화할 때 쓰는 키 버전 (1~255)
 * @param hashKey 검색용 HMAC-SHA256 키 (Base64, 32바이트 이상). 바꾸면 기존 해시로 검색할 수 없으므로 교체 시 재계산이 필요하다.
 */
@ConfigurationProperties("sigma.crypto")
public record CryptoProperties(
    Map<Integer, String> piiKeys, int currentKeyVersion, String hashKey) {}
