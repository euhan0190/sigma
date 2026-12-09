package com.sigma.ai;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 — AI 연동. 학원이 자기 API 키를 등록하면 그 키로 AI를 부르고(운영사 한도·과금 없음), 없으면 운영사 공용 키를 쓴다(학원이 허용한 경우).
 *
 * <p>학원 키는 학원 데이터(RLS)로 저장하고 끝 4자리만 돌려준다. 이번 달 사용량은 플랫폼 사용 기록에서 이 학원 것만 읽는다. 권한: SETTINGS_WRITE.
 */
@RestController
@RequestMapping("/api/v1/academy/settings/llm")
class TenantLlmSettingsController {

  record OwnUsage(String month, long calls, long inputTokens, long outputTokens) {}

  record TenantLlmView(
      String activeProvider,
      boolean useShared,
      boolean sharedAvailable,
      String sharedProviderLabel,
      String keySource,
      List<LlmAdminController.ProviderView> providers,
      OwnUsage ownUsage,
      LlmGateway.AiUsage sharedUsage) {}

  record SetActive(String provider) {}

  record SetUseShared(@NotNull Boolean useShared) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final PlatformDb platform;
  private final PiiCipher cipher;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final LlmGateway gateway;

  TenantLlmSettingsController(
      DataSource dataSource,
      PlatformTransactionManager transactionManager,
      PlatformDb platform,
      PiiCipher cipher,
      AccessGuard guard,
      AuditLogger audit,
      LlmGateway gateway) {
    this.jdbc = JdbcClient.create(dataSource);
    this.tx = new TransactionTemplate(transactionManager);
    this.platform = platform;
    this.cipher = cipher;
    this.guard = guard;
    this.audit = audit;
    this.gateway = gateway;
  }

  @GetMapping
  TenantLlmView get() {
    CurrentUser user = guard.read(Permission.SETTINGS_WRITE);
    return view(user.tenantId());
  }

  @PutMapping("/providers/{provider}")
  TenantLlmView saveProvider(
      @PathVariable String provider, @Valid @RequestBody LlmAdminController.SaveProvider r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    LlmProvider p = LlmProvider.parse(provider);
    boolean newKey = r.apiKey() != null && !r.apiKey().isBlank();
    String baseUrl = r.baseUrl() == null || r.baseUrl().isBlank() ? null : r.baseUrl().strip();
    if (baseUrl != null && !baseUrl.matches("^https?://.+")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "API 주소는 http(s)://로 시작해야 합니다.");
    }
    tx.executeWithoutResult(
        status -> {
          boolean keyStored =
              jdbc.sql("select api_key_enc is not null from tenant_llm_provider where provider = ?")
                  .param(p.name())
                  .query(Boolean.class)
                  .optional()
                  .orElse(false);
          if (Boolean.TRUE.equals(r.enabled()) && !newKey && !keyStored) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사용하려면 API 키를 입력하세요.");
          }
          jdbc.sql(
                  """
                  insert into tenant_llm_provider (tenant_id, provider, enabled, model, base_url, updated_by, updated_at)
                  values (?, ?, coalesce(?, false), ?, ?, ?, now())
                  on conflict (tenant_id, provider) do update
                     set enabled = coalesce(?, tenant_llm_provider.enabled),
                         model = coalesce(?, tenant_llm_provider.model),
                         base_url = excluded.base_url, updated_by = excluded.updated_by, updated_at = now()
                  """)
              .params(
                  user.tenantId(),
                  p.name(),
                  r.enabled(),
                  blankToNull(r.model()),
                  baseUrl,
                  user.userId(),
                  r.enabled(),
                  blankToNull(r.model()))
              .update();
          if (newKey) {
            String key = r.apiKey().strip();
            jdbc.sql(
                    """
                    update tenant_llm_provider
                       set api_key_enc = ?, api_key_last4 = ?, api_key_updated_at = now(),
                           last_tested_at = null, last_test_ok = null, last_test_message = null
                     where provider = ?
                    """)
                .params(
                    cipher.encrypt(key),
                    key.length() <= 4 ? "" : key.substring(key.length() - 4),
                    p.name())
                .update();
          }
          if (Boolean.FALSE.equals(r.enabled())) {
            jdbc.sql(
                    "update tenant_llm_setting set active_provider = null, updated_by = ?, updated_at = now() where active_provider = ?")
                .params(user.userId(), p.name())
                .update();
          }
        });
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_LLM",
        null,
        Map.of(
            "provider",
            p.name(),
            "enabled",
            String.valueOf(r.enabled()),
            "apiKeyChanged",
            String.valueOf(newKey)));
    return view(user.tenantId());
  }

  @PutMapping("/active")
  TenantLlmView setActive(@RequestBody SetActive r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    String value =
        r.provider() == null || r.provider().isBlank()
            ? null
            : LlmProvider.parse(r.provider()).name();
    tx.executeWithoutResult(
        status -> {
          if (value != null) {
            boolean ready =
                jdbc.sql(
                        "select enabled and api_key_enc is not null from tenant_llm_provider where provider = ?")
                    .param(value)
                    .query(Boolean.class)
                    .optional()
                    .orElse(false);
            if (!ready) {
              throw new BusinessException(
                  ErrorCode.VALIDATION_FAILED,
                  LlmProvider.valueOf(value).label() + "를 쓰려면 먼저 API 키를 넣고 '사용'으로 저장하세요.");
            }
          }
          upsertSetting(user, "active_provider", value);
        });
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_LLM_ACTIVE",
        null,
        Map.of("provider", String.valueOf(value)));
    return view(user.tenantId());
  }

  @PutMapping("/use-shared")
  TenantLlmView setUseShared(@Valid @RequestBody SetUseShared r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    tx.executeWithoutResult(status -> upsertSetting(user, "use_shared", r.useShared()));
    return view(user.tenantId());
  }

  @PostMapping("/providers/{provider}/test")
  LlmAdminController.TestResult test(@PathVariable String provider) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    LlmProvider p = LlmProvider.parse(provider);
    LlmAdminController.TestResult result;
    try {
      LlmGateway.LlmResult out = gateway.testTenant(user.tenantId(), p);
      result =
          new LlmAdminController.TestResult(
              true,
              "연결 성공 · " + out.model() + " (토큰 " + (out.inputTokens() + out.outputTokens()) + ")");
    } catch (BusinessException ex) {
      result = new LlmAdminController.TestResult(false, ex.getMessage());
    }
    LlmAdminController.TestResult saved = result;
    tx.executeWithoutResult(
        status ->
            jdbc.sql(
                    "update tenant_llm_provider set last_tested_at = now(), last_test_ok = ?, last_test_message = ? where provider = ?")
                .params(saved.ok(), saved.message(), p.name())
                .update());
    return result;
  }

  // ---------------------------------------------------------------------
  private void upsertSetting(CurrentUser user, String column, Object value) {
    // column은 이 클래스의 상수만 넘긴다
    jdbc.sql(
            "insert into tenant_llm_setting (tenant_id, "
                + column
                + ", updated_by, updated_at) values (?, ?, ?, now()) on conflict (tenant_id) do update set "
                + column
                + " = excluded."
                + column
                + ", updated_by = excluded.updated_by, updated_at = now()")
        .params(user.tenantId(), value, user.userId())
        .update();
  }

  private TenantLlmView view(UUID tenantId) {
    record Setting(String active, boolean useShared) {}
    record Loaded(Setting setting, Map<String, Map<String, Object>> rows) {}
    Loaded loaded =
        tx.execute(
            status -> {
              Setting s =
                  jdbc.sql("select active_provider, use_shared from tenant_llm_setting")
                      .query((rs, i) -> new Setting(rs.getString(1), rs.getBoolean(2)))
                      .optional()
                      .orElse(new Setting(null, true));
              Map<String, Map<String, Object>> rows = new java.util.HashMap<>();
              jdbc.sql("select * from tenant_llm_provider")
                  .query()
                  .listOfRows()
                  .forEach(row -> rows.put((String) row.get("provider"), row));
              return new Loaded(s, rows);
            });
    List<LlmAdminController.ProviderView> providers = new ArrayList<>();
    for (LlmProvider p : LlmProvider.values()) {
      Map<String, Object> row = loaded.rows().getOrDefault(p.name(), Map.of());
      boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
      Boolean lastOk = (Boolean) row.get("last_test_ok");
      String model = (String) row.get("model");
      providers.add(
          new LlmAdminController.ProviderView(
              p.name(),
              p.label(),
              enabled,
              model == null || model.isBlank() ? p.defaultModel() : model,
              p.defaultModel(),
              (String) row.get("base_url"),
              new LlmAdminController.MaskedSecret(
                  row.get("api_key_enc") != null,
                  (String) row.get("api_key_last4"),
                  instant(row.get("api_key_updated_at"))),
              p.supportsFiles(),
              p.supportsImages(),
              !enabled ? "OFF" : lastOk == null ? "NOT_TESTED" : lastOk ? "OK" : "ERROR",
              instant(row.get("last_tested_at")),
              (String) row.get("last_test_message")));
    }
    Optional<LlmCaller.Config> shared = gateway.platformConfig();
    Optional<LlmGateway.Resolved> resolved = gateway.resolve(tenantId);
    YearMonth month = AiQuota.currentMonth();
    OwnUsage own =
        platform
            .jdbc()
            .sql(
                """
                select count(*), coalesce(sum(input_tokens), 0), coalesce(sum(output_tokens), 0)
                  from llm_usage_log
                 where tenant_id = ? and key_source = 'TENANT' and created_at >= ? and created_at < ?
                """)
            .params(tenantId, AiQuota.start(month), AiQuota.start(month.plusMonths(1)))
            .query(
                (rs, i) ->
                    new OwnUsage(month.toString(), rs.getLong(1), rs.getLong(2), rs.getLong(3)))
            .single();
    return new TenantLlmView(
        loaded.setting().active(),
        loaded.setting().useShared(),
        shared.isPresent(),
        shared.map(c -> c.provider().label()).orElse(null),
        resolved.map(LlmGateway.Resolved::keySource).orElse(null),
        providers,
        own,
        shared.isPresent() ? gateway.sharedUsage(tenantId) : null);
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
