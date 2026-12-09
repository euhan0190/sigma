package com.sigma.ai;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 — 운영사 공용 AI(LLM) 키 (학원이 자체 키를 등록하지 않았을 때 쓰는 키). 공급자별 API 키·모델, 지금 쓰는 공급자, 연결 테스트, 이번 달 사용량과
 * 최근 호출 기록(학원 키 호출 포함, keySource로 구분).
 *
 * <p>경로가 {@code /api/v1/platform/integrations/**} 라 최고 관리자만 접근할 수 있다 (SecurityConfig). API 키는 끝
 * 4자리만 돌려준다.
 */
@RestController
@RequestMapping("/api/v1/platform/integrations/llm")
class LlmAdminController {

  record MaskedSecret(boolean configured, String last4, Instant updatedAt) {}

  record ProviderView(
      String provider,
      String label,
      boolean enabled,
      String model,
      String defaultModel,
      String baseUrl,
      MaskedSecret apiKey,
      boolean supportsFiles,
      boolean supportsImages,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record Usage(String month, long calls, long failures, long inputTokens, long outputTokens) {}

  record RecentCall(
      Instant at,
      String tenantName,
      String keySource,
      String provider,
      String model,
      String purpose,
      boolean ok,
      int inputTokens,
      int outputTokens,
      String message) {}

  record LlmView(
      String activeProvider, List<ProviderView> providers, Usage usage, List<RecentCall> recent) {}

  /** apiKey: null이면 그대로, 문자열이면 교체 (다른 연동 설정과 같은 규칙) */
  record SaveProvider(
      Boolean enabled,
      @Size(max = 100) String model,
      @Size(max = 300) String baseUrl,
      @Size(max = 500) String apiKey) {}

  record SetActive(String provider) {}

  record TestResult(boolean ok, String message) {}

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AuditLogger audit;
  private final LlmGateway gateway;

  LlmAdminController(PlatformDb db, PiiCipher cipher, AuditLogger audit, LlmGateway gateway) {
    this.db = db;
    this.cipher = cipher;
    this.audit = audit;
    this.gateway = gateway;
  }

  @GetMapping
  LlmView get() {
    String active =
        db.jdbc()
            .sql("select active_provider from llm_setting where id = 1")
            .query(String.class)
            .optional()
            .orElse(null);
    List<ProviderView> providers = new ArrayList<>();
    for (LlmProvider p : LlmProvider.values()) {
      Map<String, Object> row =
          db.jdbc()
              .sql("select * from llm_provider_setting where provider = ?")
              .param(p.name())
              .query()
              .singleRow();
      boolean enabled = (Boolean) row.get("enabled");
      Boolean lastOk = (Boolean) row.get("last_test_ok");
      providers.add(
          new ProviderView(
              p.name(),
              p.label(),
              enabled,
              (String) row.get("model"),
              p.defaultModel(),
              (String) row.get("base_url"),
              new MaskedSecret(
                  row.get("api_key_enc") != null,
                  (String) row.get("api_key_last4"),
                  instant(row.get("api_key_updated_at"))),
              p.supportsFiles(),
              p.supportsImages(),
              !enabled ? "OFF" : lastOk == null ? "NOT_TESTED" : lastOk ? "OK" : "ERROR",
              instant(row.get("last_tested_at")),
              (String) row.get("last_test_message")));
    }
    YearMonth month = AiQuota.currentMonth();
    Usage usage =
        db.jdbc()
            .sql(
                """
                select count(*), count(*) filter (where not ok), coalesce(sum(input_tokens), 0), coalesce(sum(output_tokens), 0)
                  from llm_usage_log where created_at >= ? and created_at < ?
                """)
            .params(AiQuota.start(month), AiQuota.start(month.plusMonths(1)))
            .query(
                (rs, i) ->
                    new Usage(
                        month.toString(),
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getLong(4)))
            .single();
    List<RecentCall> recent =
        db.jdbc()
            .sql(
                """
                select l.created_at, t.name, l.key_source, l.provider, l.model, l.purpose, l.ok, l.input_tokens, l.output_tokens, l.message
                  from llm_usage_log l left join tenant t on t.id = l.tenant_id
                 order by l.created_at desc limit 30
                """)
            .query(
                (rs, i) ->
                    new RecentCall(
                        rs.getTimestamp(1).toInstant(),
                        rs.getString(2) == null ? "운영 콘솔" : rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getBoolean(7),
                        rs.getInt(8),
                        rs.getInt(9),
                        rs.getString(10)))
            .list();
    return new LlmView(active, providers, usage, recent);
  }

  @PutMapping("/providers/{provider}")
  LlmView saveProvider(@PathVariable String provider, @Valid @RequestBody SaveProvider r) {
    CurrentUser user = CurrentUser.require();
    LlmProvider p = LlmProvider.parse(provider);
    boolean newKey = r.apiKey() != null && !r.apiKey().isBlank();
    boolean keyStored =
        db.jdbc()
            .sql("select api_key_enc is not null from llm_provider_setting where provider = ?")
            .param(p.name())
            .query(Boolean.class)
            .single();
    if (Boolean.TRUE.equals(r.enabled()) && !newKey && !keyStored) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사용하려면 API 키를 입력하세요.");
    }
    String baseUrl = r.baseUrl() == null || r.baseUrl().isBlank() ? null : r.baseUrl().strip();
    if (baseUrl != null && !baseUrl.matches("^https?://.+")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "API 주소는 http(s)://로 시작해야 합니다.");
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      """
                      update llm_provider_setting
                         set enabled = coalesce(?, enabled), model = coalesce(?, model), base_url = ?,
                             updated_by = ?, updated_at = now()
                       where provider = ?
                      """)
                  .params(
                      r.enabled(),
                      r.model() == null || r.model().isBlank() ? null : r.model().strip(),
                      baseUrl,
                      user.userId(),
                      p.name())
                  .update();
              if (newKey) {
                String key = r.apiKey().strip();
                db.jdbc()
                    .sql(
                        """
                        update llm_provider_setting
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
              // 끈 공급자를 쓰고 있었다면 AI도 끈다
              if (Boolean.FALSE.equals(r.enabled())) {
                db.jdbc()
                    .sql(
                        "update llm_setting set active_provider = null, updated_by = ?, updated_at = now() where active_provider = ?")
                    .params(user.userId(), p.name())
                    .update();
              }
            });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "LLM",
        null,
        Map.of(
            "provider",
            p.name(),
            "enabled",
            String.valueOf(r.enabled()),
            "model",
            String.valueOf(r.model()),
            "apiKeyChanged",
            String.valueOf(newKey)));
    return get();
  }

  @PutMapping("/active")
  LlmView setActive(@RequestBody SetActive r) {
    CurrentUser user = CurrentUser.require();
    String value = null;
    if (r.provider() != null && !r.provider().isBlank()) {
      LlmProvider p = LlmProvider.parse(r.provider());
      boolean ready =
          db.jdbc()
              .sql(
                  "select enabled and api_key_enc is not null from llm_provider_setting where provider = ?")
              .param(p.name())
              .query(Boolean.class)
              .single();
      if (!ready) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, p.label() + "를 쓰려면 먼저 API 키를 넣고 '사용'으로 저장하세요.");
      }
      value = p.name();
    }
    db.jdbc()
        .sql(
            "update llm_setting set active_provider = ?, updated_by = ?, updated_at = now() where id = 1")
        .params(value, user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "LLM_ACTIVE",
        null,
        Map.of("provider", String.valueOf(value)));
    return get();
  }

  @PostMapping("/providers/{provider}/test")
  TestResult test(@PathVariable String provider) {
    CurrentUser user = CurrentUser.require();
    LlmProvider p = LlmProvider.parse(provider);
    TestResult result;
    try {
      LlmGateway.LlmResult out = gateway.test(p);
      result =
          new TestResult(
              true,
              "연결 성공 · " + out.model() + " (토큰 " + (out.inputTokens() + out.outputTokens()) + ")");
    } catch (BusinessException ex) {
      result = new TestResult(false, ex.getMessage());
    }
    db.jdbc()
        .sql(
            "update llm_provider_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ? where provider = ?")
        .params(result.ok(), result.message(), p.name())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_TEST",
        "LLM",
        null,
        Map.of("provider", p.name(), "ok", String.valueOf(result.ok())));
    return result;
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
