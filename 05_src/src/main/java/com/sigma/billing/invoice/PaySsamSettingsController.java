package com.sigma.billing.invoice;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 — 결제선생 연동. 학원이 결제선생(페이민트)에서 받은 API Key·파트너 사용자 코드·파트너 매장 코드를 등록하면 청구서 결제 안내를 결제선생 모바일 청구서로
 * 보낸다. API Key는 암호화해 저장하고 끝 4자리만 돌려준다. 권한: SETTINGS_WRITE.
 */
@RestController
@RequestMapping("/api/v1/academy/settings/payssam")
class PaySsamSettingsController {

  record Secret(boolean configured, String last4, Instant updatedAt) {}

  record View(
      boolean enabled,
      String env,
      String sandboxUrl,
      String baseUrl,
      Secret apiKey,
      String member,
      String merchant,
      String sendType,
      String billIssuer,
      int expireDays,
      String callbackUrl,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record Save(
      @NotNull Boolean enabled,
      @NotNull @Pattern(regexp = "SANDBOX|PROD") String env,
      @Size(max = 300) String baseUrl,
      @Size(max = 32, message = "API Key는 32자 이하입니다") String apiKey,
      @Size(max = 60) String member,
      @Size(max = 60) String merchant,
      @NotNull @Pattern(regexp = "TALK|URL") String sendType,
      @Size(max = 50, message = "발급처명은 50자 이하입니다") String billIssuer,
      @NotNull @Min(1) @Max(90) Integer expireDays) {}

  record TestResult(boolean ok, String message) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final PiiCipher cipher;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final PaySsam paySsam;

  PaySsamSettingsController(
      DataSource dataSource,
      PlatformTransactionManager transactionManager,
      PiiCipher cipher,
      AccessGuard guard,
      AuditLogger audit,
      PaySsam paySsam) {
    this.jdbc = JdbcClient.create(dataSource);
    this.tx = new TransactionTemplate(transactionManager);
    this.cipher = cipher;
    this.guard = guard;
    this.audit = audit;
    this.paySsam = paySsam;
  }

  @GetMapping
  View get() {
    CurrentUser user = guard.read(Permission.SETTINGS_WRITE);
    return tx.execute(status -> view(user.tenantId()));
  }

  @PutMapping
  View save(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    boolean newKey = r.apiKey() != null && !r.apiKey().isBlank();
    String baseUrl = blankToNull(r.baseUrl());
    // 로컬 시험 서버(http://localhost)만 http를 허용한다
    if (baseUrl != null
        && !baseUrl.matches("^https://.+")
        && !baseUrl.matches("^http://(localhost|127\\.0\\.0\\.1)(:\\d+)?(/.*)?$")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "운영 API 주소는 https://로 시작해야 합니다.");
    }
    View saved =
        tx.execute(
            status -> {
              boolean keyStored =
                  jdbc.sql("select api_key_enc is not null from tenant_payssam_setting")
                      .query(Boolean.class)
                      .optional()
                      .orElse(false);
              if (r.enabled()) {
                if (!newKey && !keyStored) {
                  throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사용하려면 API Key를 입력하세요.");
                }
                if (blankToNull(r.member()) == null || blankToNull(r.merchant()) == null) {
                  throw new BusinessException(
                      ErrorCode.VALIDATION_FAILED,
                      "사용하려면 파트너 사용자 코드(member)와 매장 코드(merchant)를 입력하세요.");
                }
                if ("PROD".equals(r.env()) && baseUrl == null) {
                  throw new BusinessException(
                      ErrorCode.VALIDATION_FAILED, "운영 환경은 결제선생이 알려 준 운영 API 주소를 입력하세요.");
                }
              }
              jdbc.sql(
                      """
                      insert into tenant_payssam_setting (tenant_id, enabled, env, base_url, member_code, merchant_code,
                                                          send_type, bill_issuer, expire_days, updated_by, updated_at)
                      values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                      on conflict (tenant_id) do update
                         set enabled = excluded.enabled, env = excluded.env, base_url = excluded.base_url,
                             member_code = excluded.member_code, merchant_code = excluded.merchant_code,
                             send_type = excluded.send_type, bill_issuer = excluded.bill_issuer,
                             expire_days = excluded.expire_days, updated_by = excluded.updated_by, updated_at = now()
                      """)
                  .params(
                      user.tenantId(),
                      r.enabled(),
                      r.env(),
                      baseUrl,
                      blankToNull(r.member()),
                      blankToNull(r.merchant()),
                      r.sendType(),
                      blankToNull(r.billIssuer()),
                      r.expireDays(),
                      user.userId())
                  .update();
              if (newKey) {
                String key = r.apiKey().strip();
                jdbc.sql(
                        """
                        update tenant_payssam_setting
                           set api_key_enc = ?, api_key_last4 = ?, api_key_updated_at = now(),
                               last_tested_at = null, last_test_ok = null, last_test_message = null
                        """)
                    .params(
                        cipher.encrypt(key),
                        key.length() <= 4 ? "" : key.substring(key.length() - 4))
                    .update();
              }
              return view(user.tenantId());
            });
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_PAYSSAM",
        null,
        Map.of(
            "enabled",
            String.valueOf(r.enabled()),
            "env",
            r.env(),
            "sendType",
            r.sendType(),
            "apiKeyChanged",
            String.valueOf(newKey)));
    return saved;
  }

  /** 연결 테스트: 저장된 값으로 하위사업장 쌤포인트 잔액을 조회한다 */
  @PostMapping("/test")
  TestResult test() {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    Optional<PaySsam.Config> config = tx.execute(status -> paySsam.stored());
    TestResult result;
    if (config == null || config.isEmpty()) {
      result = new TestResult(false, "API Key·사용자 코드·매장 코드(운영은 API 주소까지)를 먼저 저장하세요.");
    } else {
      try {
        int balance = paySsam.balance(config.get());
        result = new TestResult(true, "연결 성공 · 쌤포인트 잔액 " + String.format("%,d", balance) + "P");
      } catch (BusinessException ex) {
        result = new TestResult(false, ex.getMessage());
      }
    }
    TestResult saved = result;
    tx.executeWithoutResult(
        status ->
            jdbc.sql(
                    "update tenant_payssam_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ?")
                .params(saved.ok(), saved.message())
                .update());
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_TEST",
        "TENANT_PAYSSAM",
        null,
        Map.of("ok", String.valueOf(saved.ok())));
    return result;
  }

  private View view(UUID tenantId) {
    Map<String, Object> row =
        jdbc.sql("select * from tenant_payssam_setting").query().listOfRows().stream()
            .findFirst()
            .orElse(Map.of());
    boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
    Boolean lastOk = (Boolean) row.get("last_test_ok");
    Object expire = row.get("expire_days");
    return new View(
        enabled,
        row.get("env") == null ? "SANDBOX" : (String) row.get("env"),
        PaySsam.SANDBOX_URL,
        (String) row.get("base_url"),
        new Secret(
            row.get("api_key_enc") != null,
            (String) row.get("api_key_last4"),
            instant(row.get("api_key_updated_at"))),
        (String) row.get("member_code"),
        (String) row.get("merchant_code"),
        row.get("send_type") == null ? "TALK" : (String) row.get("send_type"),
        (String) row.get("bill_issuer"),
        expire == null ? 14 : ((Number) expire).intValue(),
        paySsam.callbackUrl(tenantId),
        !enabled ? "OFF" : lastOk == null ? "NOT_TESTED" : lastOk ? "OK" : "ERROR",
        instant(row.get("last_tested_at")),
        (String) row.get("last_test_message"));
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
