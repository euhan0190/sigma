package com.sigma.mail;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 — 메일 발송 연동 (FR-PA-026).
 *
 * <ul>
 *   <li>/api/v1/platform/integrations/mail : 공용 발신 계정 (가입 인증번호 메일)
 *   <li>/api/v1/platform/integrations/mail/tenants : 학원별 발신 계정
 *   <li>.../test : 실제 메일 1건 테스트 발송
 * </ul>
 *
 * 경로가 {@code /api/v1/platform/integrations/**} 라 최고 관리자만 접근할 수 있다 (SecurityConfig).
 */
@RestController
class MailAdminController {

  /** 저장된 비밀 값은 끝 4자리만 돌려준다. */
  record MaskedSecret(boolean configured, String last4, Instant updatedAt) {}

  record MailView(
      boolean enabled,
      String host,
      int port,
      String username,
      MaskedSecret password,
      String fromName,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  /** password가 null이면 기존 값 유지, 문자열이면 교체 (다른 연동 설정과 같은 규칙). */
  record SaveMail(
      Boolean enabled,
      @Size(max = 120) String host,
      @Min(1) @Max(65535) Integer port,
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String username,
      @Size(max = 200) String password,
      @Size(max = 60) String fromName) {}

  record TenantMailView(
      UUID tenantId,
      String tenantName,
      boolean enabled,
      String host,
      int port,
      String username,
      MaskedSecret password,
      String fromName,
      boolean useShared,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record SaveTenantMail(
      Boolean enabled,
      @Size(max = 120) String host,
      @Min(1) @Max(65535) Integer port,
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String username,
      @Size(max = 200) String password,
      @Size(max = 60) String fromName,
      Boolean useShared) {}

  record TestMail(@NotBlank @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String to) {}

  record TestResult(boolean ok, String message) {}

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AuditLogger audit;
  private final MailSettings settings;

  MailAdminController(PlatformDb db, PiiCipher cipher, AuditLogger audit, MailSettings settings) {
    this.db = db;
    this.cipher = cipher;
    this.audit = audit;
    this.settings = settings;
  }

  // ---------------------------------------------------------------------
  // 공용 계정
  // ---------------------------------------------------------------------
  @GetMapping("/api/v1/platform/integrations/mail")
  MailView get() {
    Map<String, Object> s =
        db.jdbc().sql("select * from mail_setting where id = 1").query().singleRow();
    return new MailView(
        (Boolean) s.get("enabled"),
        (String) s.get("host"),
        ((Number) s.get("port")).intValue(),
        (String) s.get("username"),
        masked(s.get("password_enc"), s.get("password_last4"), s.get("password_updated_at")),
        (String) s.get("from_name"),
        status(
            (Boolean) s.get("enabled"),
            !((String) s.get("username")).isBlank() && s.get("password_enc") != null,
            (Boolean) s.get("last_test_ok")),
        instant(s.get("last_tested_at")),
        (String) s.get("last_test_message"));
  }

  @PutMapping("/api/v1/platform/integrations/mail")
  MailView save(@Valid @RequestBody SaveMail r) {
    CurrentUser user = CurrentUser.require();
    boolean newPassword = hasValue(r.password());
    boolean enabled = Boolean.TRUE.equals(r.enabled());
    if (enabled && !hasValue(r.username())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "메일 발송을 켜려면 보내는 메일 주소가 필요합니다.");
    }
    if (enabled && !newPassword && !passwordStored("mail_setting", "id = 1", null)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "메일 발송을 켜려면 앱 비밀번호가 필요합니다.");
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      """
                      update mail_setting set enabled = ?, host = ?, port = ?, username = ?, from_name = ?,
                             updated_by = ?, updated_at = now()
                       where id = 1
                      """)
                  .params(
                      enabled,
                      host(r.host()),
                      port(r.port()),
                      nz(r.username()).toLowerCase(),
                      nz(r.fromName()),
                      user.userId())
                  .update();
              if (newPassword) {
                db.jdbc()
                    .sql(
                        "update mail_setting set password_enc = ?, password_last4 = ?, password_updated_at = now() where id = 1")
                    .params(cipher.encrypt(clean(r.password())), last4(clean(r.password())))
                    .update();
              }
            });
    List<String> changed =
        new ArrayList<>(List.of("enabled", "host", "port", "username", "fromName"));
    if (newPassword) {
      changed.add("password");
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "MAIL",
        null,
        Map.of("enabled", String.valueOf(enabled), "changed", changed));
    return get();
  }

  /** 공용 계정으로 실제 메일 1건을 보낸다. */
  @PostMapping("/api/v1/platform/integrations/mail/test")
  TestResult test(@Valid @RequestBody TestMail r) {
    CurrentUser user = CurrentUser.require();
    StringBuilder reason = new StringBuilder();
    TestResult result =
        trySend(settings.resolvePlatform(reason), reason, r.to().strip(), "Sigma 공용 메일 계정");
    db.jdbc()
        .sql(
            "update mail_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ? where id = 1")
        .params(result.ok(), result.message())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_TEST",
        "MAIL",
        null,
        Map.of("ok", String.valueOf(result.ok()), "to", MailSettings.mask(r.to())));
    return result;
  }

  // ---------------------------------------------------------------------
  // 학원별 계정
  // ---------------------------------------------------------------------
  @GetMapping("/api/v1/platform/integrations/mail/tenants")
  List<TenantMailView> tenants() {
    return db.jdbc()
        .sql(
            """
            select t.id, t.name,
                   coalesce(m.enabled, false)            as enabled,
                   coalesce(m.host, 'smtp.gmail.com')    as host,
                   coalesce(m.port, 587)                 as port,
                   coalesce(m.username, '')              as username,
                   m.password_enc is not null            as has_password,
                   m.password_last4, m.password_updated_at,
                   coalesce(m.from_name, '')             as from_name,
                   coalesce(m.use_shared, true)          as use_shared,
                   m.last_tested_at, m.last_test_ok, m.last_test_message
              from tenant t
              left join tenant_mail_setting m on m.tenant_id = t.id
             where t.status <> 'CANCELED'
             order by t.name
            """)
        .query(
            (rs, i) ->
                new TenantMailView(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getBoolean("enabled"),
                    rs.getString("host"),
                    rs.getInt("port"),
                    rs.getString("username"),
                    new MaskedSecret(
                        rs.getBoolean("has_password"),
                        rs.getString("password_last4"),
                        instant(rs.getTimestamp("password_updated_at"))),
                    rs.getString("from_name"),
                    rs.getBoolean("use_shared"),
                    status(
                        rs.getBoolean("enabled"),
                        !rs.getString("username").isBlank() && rs.getBoolean("has_password"),
                        (Boolean) rs.getObject("last_test_ok")),
                    instant(rs.getTimestamp("last_tested_at")),
                    rs.getString("last_test_message")))
        .list();
  }

  @PutMapping("/api/v1/platform/integrations/mail/tenants/{tenantId}")
  void saveTenant(@PathVariable UUID tenantId, @Valid @RequestBody SaveTenantMail r) {
    CurrentUser user = CurrentUser.require();
    boolean newPassword = hasValue(r.password());
    boolean enabled = Boolean.TRUE.equals(r.enabled());
    if (enabled && !hasValue(r.username())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학원 계정을 쓰려면 보내는 메일 주소가 필요합니다.");
    }
    if (enabled
        && !newPassword
        && !passwordStored("tenant_mail_setting", "tenant_id = ?", tenantId)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학원 계정을 쓰려면 앱 비밀번호가 필요합니다.");
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      """
                      insert into tenant_mail_setting (tenant_id, enabled, host, port, username, from_name, use_shared, updated_by, updated_at)
                      values (?, ?, ?, ?, ?, ?, ?, ?, now())
                      on conflict (tenant_id) do update set enabled = excluded.enabled, host = excluded.host, port = excluded.port,
                        username = excluded.username, from_name = excluded.from_name, use_shared = excluded.use_shared,
                        updated_by = excluded.updated_by, updated_at = now()
                      """)
                  .params(
                      tenantId,
                      enabled,
                      host(r.host()),
                      port(r.port()),
                      nz(r.username()).toLowerCase(),
                      nz(r.fromName()),
                      !Boolean.FALSE.equals(r.useShared()),
                      user.userId())
                  .update();
              if (newPassword) {
                db.jdbc()
                    .sql(
                        "update tenant_mail_setting set password_enc = ?, password_last4 = ?, password_updated_at = now() where tenant_id = ?")
                    .params(
                        cipher.encrypt(clean(r.password())), last4(clean(r.password())), tenantId)
                    .update();
              }
            });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "INTEGRATION_CHANGE",
        "TENANT_MAIL",
        tenantId,
        Map.of(
            "enabled", String.valueOf(enabled), "passwordReplaced", String.valueOf(newPassword)));
  }

  /** 학원 계정이 설정돼 있으면 학원 계정으로, 아니면 (허용 시) 공용 계정으로 보낸다. */
  @PostMapping("/api/v1/platform/integrations/mail/tenants/{tenantId}/test")
  TestResult testTenant(@PathVariable UUID tenantId, @Valid @RequestBody TestMail r) {
    CurrentUser user = CurrentUser.require();
    StringBuilder reason = new StringBuilder();
    Optional<MailSettings.Outbox> outbox = settings.resolveTenant(tenantId, reason);
    TestResult result =
        trySend(outbox, reason, r.to().strip(), outbox.map(MailSettings.Outbox::label).orElse(""));
    db.jdbc()
        .sql(
            """
            insert into tenant_mail_setting (tenant_id, last_tested_at, last_test_ok, last_test_message)
            values (?, now(), ?, ?)
            on conflict (tenant_id) do update set last_tested_at = now(), last_test_ok = excluded.last_test_ok,
              last_test_message = excluded.last_test_message
            """)
        .params(tenantId, result.ok(), result.message())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "INTEGRATION_TEST",
        "TENANT_MAIL",
        tenantId,
        Map.of("ok", String.valueOf(result.ok()), "to", MailSettings.mask(r.to())));
    return result;
  }

  // ---------------------------------------------------------------------
  private TestResult trySend(
      Optional<MailSettings.Outbox> outbox, StringBuilder reason, String to, String label) {
    if (outbox.isEmpty()) {
      return new TestResult(false, reason.toString());
    }
    try {
      settings.send(
          outbox.get(),
          to,
          "[Sigma 학원관리] 메일 발송 테스트",
          """
          메일 발송 설정이 정상입니다.

          이 메일은 운영 콘솔 > 연동 설정 > 메일 발송의 '테스트 발송'으로 보낸 것입니다.
          받은 주소: %s
          보낸 계정: %s
          """
              .formatted(to, label));
    } catch (BusinessException ex) {
      return new TestResult(false, ex.getMessage());
    }
    return new TestResult(true, "테스트 메일을 보냈습니다 (" + MailSettings.mask(to) + ")");
  }

  private boolean passwordStored(String table, String where, UUID param) {
    var sql = db.jdbc().sql("select password_enc is not null from " + table + " where " + where);
    if (param != null) {
      sql = sql.param(param);
    }
    return sql.query(Boolean.class).optional().orElse(false);
  }

  private static String status(boolean enabled, boolean configured, Boolean lastTestOk) {
    if (!configured) {
      return "NOT_CONFIGURED";
    }
    if (!enabled) {
      return "DISABLED";
    }
    return Boolean.FALSE.equals(lastTestOk) ? "ERROR" : "CONNECTED";
  }

  private static MaskedSecret masked(Object enc, Object last4, Object updatedAt) {
    return new MaskedSecret(enc != null, (String) last4, instant(updatedAt));
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }

  private static boolean hasValue(String s) {
    return s != null && !s.isBlank();
  }

  private static String nz(String s) {
    return s == null ? "" : s.strip();
  }

  private static String host(String s) {
    return hasValue(s) ? s.strip() : "smtp.gmail.com";
  }

  private static int port(Integer p) {
    return p == null ? 587 : p;
  }

  /** Google 앱 비밀번호는 화면에 4자씩 띄어서 보여 준다. 공백은 빼고 저장한다 */
  private static String clean(String password) {
    return password.replaceAll("\\s", "");
  }

  private static String last4(String secret) {
    return secret.length() <= 4 ? "" : secret.substring(secret.length() - 4);
  }
}
