package com.sigma.messaging.dispatch;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sigma 문자 앱(APK) 내려받기 (로그인 없음). 학원 설정 > 휴대폰 문자 화면의 [앱 내려받기]·QR이 이 주소를 연다. APK와 버전 정보는 빌드할 때
 * 05_src/android-sms에서 만들어 classpath의 sms-app/에 넣는다.
 */
@RestController
@RequestMapping("/api/v1/public/sms-app")
class SmsAppDownloadController {

  static final String APK = "sms-app/sigma-sms.apk";
  static final String VERSION = "sms-app/version.properties";
  private static final MediaType APK_TYPE =
      MediaType.parseMediaType("application/vnd.android.package-archive");

  @GetMapping("/sigma-sms.apk")
  ResponseEntity<Resource> apk() throws IOException {
    Resource apk = new ClassPathResource(APK);
    if (!apk.exists()) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok()
        .contentType(APK_TYPE)
        .contentLength(apk.contentLength())
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename("sigma-sms.apk").build().toString())
        .body(apk);
  }

  /** 배포된 앱 버전 (화면 표시·앱 업데이트 안내용). 앱이 없으면 available=false */
  @GetMapping("/info")
  Map<String, Object> info() throws IOException {
    Resource apk = new ClassPathResource(APK);
    Resource version = new ClassPathResource(VERSION);
    if (!apk.exists() || !version.exists()) {
      return Map.of("available", false);
    }
    Properties p = new Properties();
    try (InputStream in = version.getInputStream()) {
      p.load(in);
    }
    return Map.of(
        "available",
        true,
        "versionName",
        p.getProperty("versionName", ""),
        "versionCode",
        Integer.parseInt(p.getProperty("versionCode", "0")),
        "size",
        apk.contentLength());
  }
}
