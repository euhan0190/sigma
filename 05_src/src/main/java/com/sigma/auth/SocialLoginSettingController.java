package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 간편 로그인(카카오·네이버·구글) 키 관리 — 운영 콘솔, 최고 관리자 전용 (FR-PA-026).
 *
 * <p>Client Secret은 암호화해 저장하고 응답에는 끝 4자리만 준다. 저장 요청의 clientSecret이 null이면 기존 값을 유지한다.
 */
@RestController
@RequestMapping("/api/v1/platform/integrations/social")
class SocialLoginSettingController {

  record MaskedSecret(boolean configured, String last4, Instant updatedAt) {}

  record SocialSetting(
      String provider,
      boolean enabled,
      String clientId,
      MaskedSecret clientSecret,
      String redirectUri,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record SaveRequest(
      Boolean enabled, @Size(max = 200) String clientId, @Size(max = 300) String clientSecret) {}

  record TestResult(boolean ok, String message) {}

  /** 간편 로그인 전체 사용 여부. 끄면 로그인 화면에 소셜 로그인 버튼이 보이지 않는다 */
  record MasterSetting(boolean enabled, Instant updatedAt) {}

  record MasterRequest(Boolean enabled) {}

  /** 인가 서버 주소 (연결 테스트용) */
  private static final Map<String, String> AUTHORIZE_URL =
      Map.of(
          "KAKAO", "https://kauth.kakao.com/oauth/authorize",
          "NAVER", "https://nid.naver.com/oauth2.0/authorize",
          "GOOGLE", "https://accounts.google.com/o/oauth2/v2/auth");

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AuditLogger audit;
  private final String publicBaseUrl;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(5))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  SocialLoginSettingController(
      PlatformDb db,
      PiiCipher cipher,
      AuditLogger audit,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.db = db;
    this.cipher = cipher;
    this.audit = audit;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  @GetMapping
  List<SocialSetting> list() {
    return db
        .jdbc()
        .sql(
            "select * from social_login_setting order by case provider when 'KAKAO' then 1 when 'NAVER' then 2 else 3 end")
        .query()
        .listOfRows()
        .stream()
        .map(this::toView)
        .toList();
  }

  @PutMapping("/{provider}")
  SocialSetting save(@PathVariable String provider, @RequestBody SaveRequest request) {
    String p = provider(provider);
    CurrentUser user = CurrentUser.require();
    String clientId = request.clientId() == null ? "" : request.clientId().strip();
    boolean newSecret = request.clientSecret() != null && !request.clientSecret().isBlank();
    boolean hasSecret =
        newSecret
            || db.jdbc()
                .sql(
                    "select client_secret_enc is not null from social_login_setting where provider = ?")
                .param(p)
                .query(Boolean.class)
                .single();
    if (Boolean.TRUE.equals(request.enabled()) && (clientId.isEmpty() || !hasSecret)) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "사용하려면 Client ID와 Client Secret을 모두 입력해야 합니다.");
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      "update social_login_setting set enabled = ?, client_id = ?, updated_by = ?, updated_at = now() where provider = ?")
                  .params(Boolean.TRUE.equals(request.enabled()), clientId, user.userId(), p)
                  .update();
              if (newSecret) {
                String secret = request.clientSecret().strip();
                db.jdbc()
                    .sql(
                        "update social_login_setting set client_secret_enc = ?, client_secret_last4 = ?, client_secret_updated_at = now() where provider = ?")
                    .params(cipher.encrypt(secret), last4(secret), p)
                    .update();
              }
            });
    List<String> changed = new ArrayList<>(List.of("enabled", "clientId"));
    if (newSecret) {
      changed.add("clientSecret");
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "SOCIAL_" + p,
        null,
        Map.of("enabled", Boolean.TRUE.equals(request.enabled()), "changed", changed));
    return list().stream().filter(s -> s.provider().equalsIgnoreCase(p)).findFirst().orElseThrow();
  }

  @GetMapping("/master")
  MasterSetting master() {
    return db.jdbc()
        .sql("select social_login_enabled, updated_at from platform_setting where id = 1")
        .query(
            (rs, i) ->
                new MasterSetting(
                    rs.getBoolean("social_login_enabled"),
                    rs.getTimestamp("updated_at").toInstant()))
        .single();
  }

  @PutMapping("/master")
  MasterSetting saveMaster(@RequestBody MasterRequest request) {
    if (request.enabled() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사용 여부를 선택하세요.");
    }
    CurrentUser user = CurrentUser.require();
    db.jdbc()
        .sql(
            "update platform_setting set social_login_enabled = ?, updated_by = ?, updated_at = now() where id = 1")
        .params(request.enabled(), user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "SOCIAL_LOGIN",
        null,
        Map.of("enabled", request.enabled()));
    return master();
  }

  /** 설정 완료 여부와 인가 서버 접속을 확인한다. 자격 증명이 맞는지는 실제 로그인으로만 확인할 수 있다. */
  @PostMapping("/{provider}/test")
  TestResult test(@PathVariable String provider) {
    String p = provider(provider);
    Map<String, Object> row =
        db.jdbc()
            .sql(
                "select client_id, client_secret_enc is not null as has_secret from social_login_setting where provider = ?")
            .param(p)
            .query()
            .singleRow();
    TestResult result;
    if (((String) row.get("client_id")).isBlank() || !(Boolean) row.get("has_secret")) {
      result = new TestResult(false, "Client ID 또는 Client Secret이 설정되지 않았습니다");
    } else {
      try {
        HttpResponse<Void> response =
            http.send(
                HttpRequest.newBuilder(URI.create(AUTHORIZE_URL.get(p)))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.discarding());
        result =
            response.statusCode() < 500
                ? new TestResult(true, "설정 확인 · 인가 서버 접속 정상 (자격 증명은 실제 로그인으로 확인)")
                : new TestResult(false, "인가 서버 응답 오류 (HTTP " + response.statusCode() + ")");
      } catch (Exception ex) {
        result = new TestResult(false, "인가 서버에 접속하지 못했습니다: " + ex.getClass().getSimpleName());
      }
    }
    db.jdbc()
        .sql(
            "update social_login_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ? where provider = ?")
        .params(result.ok(), result.message(), p)
        .update();
    return result;
  }

  private SocialSetting toView(Map<String, Object> r) {
    String p = (String) r.get("provider");
    boolean configured =
        !((String) r.get("client_id")).isBlank() && r.get("client_secret_enc") != null;
    boolean enabled = (Boolean) r.get("enabled");
    Boolean lastOk = (Boolean) r.get("last_test_ok");
    String status =
        !configured
            ? "NOT_CONFIGURED"
            : Boolean.FALSE.equals(lastOk) ? "ERROR" : enabled ? "CONNECTED" : "DISABLED";
    return new SocialSetting(
        p.toLowerCase(Locale.ROOT),
        enabled,
        (String) r.get("client_id"),
        new MaskedSecret(
            r.get("client_secret_enc") != null,
            (String) r.get("client_secret_last4"),
            instant(r.get("client_secret_updated_at"))),
        publicBaseUrl + "/api/v1/auth/oauth2/" + p.toLowerCase(Locale.ROOT) + "/callback",
        status,
        instant(r.get("last_tested_at")),
        (String) r.get("last_test_message"));
  }

  private static String provider(String value) {
    String p = value.toUpperCase(Locale.ROOT);
    if (!AUTHORIZE_URL.containsKey(p)) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "지원하지 않는 간편 로그인입니다.");
    }
    return p;
  }

  static String last4(String secret) {
    return secret.length() <= 4 ? "" : secret.substring(secret.length() - 4);
  }

  static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
