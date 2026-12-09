package com.sigma.ai;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 — AI 사용량 한도·과금. 요금제별 기본값(월 포함 토큰, 초과 정책·단가·상한)과 학원별 예외, 학원별 월 사용량·초과 청구 예정 금액.
 *
 * <p>초과 금액은 '청구 예정'으로만 보여주고 구독 청구서에 자동으로 넣지는 않는다.
 */
@RestController
@RequestMapping("/api/v1/platform/integrations/llm/billing")
class LlmBillingController {

  record PlanQuota(
      UUID planId,
      String planCode,
      String planName,
      boolean aiEnabled,
      Long includedTokens,
      String overagePolicy,
      BigDecimal overagePricePer1k,
      Long overageCapTokens) {}

  record SavePlanQuota(
      @NotNull Boolean aiEnabled,
      @Min(0) Long includedTokens,
      @NotNull @Pattern(regexp = "BLOCK|CHARGE", message = "초과 정책을 선택하세요") String overagePolicy,
      @DecimalMin("0") @DecimalMax("100000") BigDecimal overagePricePer1k,
      @Min(0) Long overageCapTokens) {}

  record TenantRow(
      UUID tenantId,
      String tenantName,
      String planCode,
      String planName,
      long calls,
      long failures,
      long usedTokens,
      Long includedTokens,
      long overageTokens,
      long overageCharge,
      String policy,
      String status,
      boolean hasOverride,
      long ownKeyCalls,
      long ownKeyTokens,
      boolean usesOwnKey) {}

  record Totals(long calls, long usedTokens, long overageCharge) {}

  record TenantUsage(String month, Totals totals, List<TenantRow> rows) {}

  /** 항목이 null이면 요금제 값을 쓴다. 모두 null이면 예외를 지운다 */
  record TenantOverride(
      Boolean aiEnabled,
      @Min(0) Long includedTokens,
      @Pattern(regexp = "BLOCK|CHARGE", message = "초과 정책을 선택하세요") String overagePolicy,
      @DecimalMin("0") @DecimalMax("100000") BigDecimal overagePricePer1k,
      @Min(0) Long overageCapTokens,
      @Size(max = 500) String memo) {}

  private final PlatformDb db;
  private final AuditLogger audit;
  private final AiQuota quota;

  LlmBillingController(PlatformDb db, AuditLogger audit, AiQuota quota) {
    this.db = db;
    this.audit = audit;
    this.quota = quota;
  }

  @GetMapping("/plans")
  List<PlanQuota> plans() {
    return db.jdbc()
        .sql(
            """
            select p.id, p.code, p.name, coalesce(q.ai_enabled, false), q.included_tokens,
                   coalesce(q.overage_policy, 'BLOCK'), coalesce(q.overage_price_per_1k, 0), q.overage_cap_tokens
              from plan p left join llm_plan_quota q on q.plan_id = p.id
             where p.status = 'ACTIVE'
             order by p.sort_order, p.monthly_price
            """)
        .query(
            (rs, i) ->
                new PlanQuota(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getBoolean(4),
                    rs.getObject(5, Long.class),
                    rs.getString(6),
                    rs.getBigDecimal(7),
                    rs.getObject(8, Long.class)))
        .list();
  }

  @PutMapping("/plans/{planCode}")
  List<PlanQuota> savePlan(@PathVariable String planCode, @Valid @RequestBody SavePlanQuota r) {
    CurrentUser user = CurrentUser.require();
    UUID planId =
        db.jdbc()
            .sql("select id from plan where code = ?")
            .param(planCode)
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "요금제를 찾을 수 없습니다."));
    db.jdbc()
        .sql(
            """
            insert into llm_plan_quota (plan_id, ai_enabled, included_tokens, overage_policy, overage_price_per_1k,
                                        overage_cap_tokens, updated_by, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, now())
            on conflict (plan_id) do update set ai_enabled = excluded.ai_enabled, included_tokens = excluded.included_tokens,
                   overage_policy = excluded.overage_policy, overage_price_per_1k = excluded.overage_price_per_1k,
                   overage_cap_tokens = excluded.overage_cap_tokens, updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(
            planId,
            r.aiEnabled(),
            r.includedTokens(),
            r.overagePolicy(),
            r.overagePricePer1k() == null ? BigDecimal.ZERO : r.overagePricePer1k(),
            "CHARGE".equals(r.overagePolicy()) ? r.overageCapTokens() : null,
            user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "AI_QUOTA_CHANGE",
        "PLAN",
        planId,
        Map.of("plan", planCode, "policy", r.overagePolicy()));
    return plans();
  }

  @GetMapping("/tenants")
  TenantUsage tenants(@RequestParam(required = false) String month) {
    YearMonth ym = parseMonth(month);
    List<UUID> tenantIds =
        db.jdbc().sql("select id from tenant order by name").query(UUID.class).list();
    Map<UUID, long[]> usage = new HashMap<>();
    db.jdbc()
        .sql(
            """
            select tenant_id,
                   count(*) filter (where key_source = 'PLATFORM'),
                   count(*) filter (where key_source = 'PLATFORM' and not ok),
                   coalesce(sum(input_tokens + output_tokens) filter (where key_source = 'PLATFORM'), 0),
                   count(*) filter (where key_source = 'TENANT'),
                   coalesce(sum(input_tokens + output_tokens) filter (where key_source = 'TENANT'), 0)
              from llm_usage_log where tenant_id is not null and created_at >= ? and created_at < ?
             group by tenant_id
            """)
        .params(AiQuota.start(ym), AiQuota.start(ym.plusMonths(1)))
        .query(
            (rs, i) ->
                usage.put(
                    rs.getObject(1, UUID.class),
                    new long[] {
                      rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6)
                    }))
        .list();
    Map<UUID, String> names = new HashMap<>();
    db.jdbc()
        .sql("select id, name from tenant")
        .query((rs, i) -> names.put(rs.getObject(1, UUID.class), rs.getString(2)))
        .list();
    // 학원 자체 키를 쓰는 학원 (고른 공급자가 켜져 있고 키가 있음)
    java.util.Set<UUID> ownKey =
        new java.util.HashSet<>(
            db.jdbc()
                .sql(
                    """
                    select s.tenant_id from tenant_llm_setting s
                      join tenant_llm_provider p on p.tenant_id = s.tenant_id and p.provider = s.active_provider
                     where p.enabled and p.api_key_enc is not null
                    """)
                .query(UUID.class)
                .list());
    long calls = 0;
    long tokens = 0;
    long charge = 0;
    List<TenantRow> rows = new java.util.ArrayList<>();
    for (UUID id : tenantIds) {
      AiQuota.Effective e = quota.effective(id);
      long[] u = usage.getOrDefault(id, new long[] {0, 0, 0, 0, 0});
      long overageCharge = AiQuota.overageCharge(e, u[2]);
      rows.add(
          new TenantRow(
              id,
              names.get(id),
              e.planCode(),
              e.planName(),
              u[0],
              u[1],
              u[2],
              e.includedTokens(),
              AiQuota.overageTokens(e, u[2]),
              overageCharge,
              e.overagePolicy(),
              status(e, u[2]),
              e.hasOverride(),
              u[3],
              u[4],
              ownKey.contains(id)));
      calls += u[0];
      tokens += u[2];
      charge += overageCharge;
    }
    rows.sort(
        java.util.Comparator.comparingLong(TenantRow::usedTokens)
            .reversed()
            .thenComparing(
                TenantRow::tenantName, java.util.Comparator.nullsLast(String::compareTo)));
    return new TenantUsage(ym.toString(), new Totals(calls, tokens, charge), rows);
  }

  @GetMapping("/tenants/{tenantId}/override")
  TenantOverride getOverride(@PathVariable UUID tenantId) {
    return db.jdbc()
        .sql(
            """
            select ai_enabled, included_tokens, overage_policy, overage_price_per_1k, overage_cap_tokens, memo
              from llm_tenant_quota where tenant_id = ?
            """)
        .param(tenantId)
        .query(
            (rs, i) ->
                new TenantOverride(
                    rs.getObject(1, Boolean.class),
                    rs.getObject(2, Long.class),
                    rs.getString(3),
                    rs.getBigDecimal(4),
                    rs.getObject(5, Long.class),
                    rs.getString(6)))
        .optional()
        .orElse(new TenantOverride(null, null, null, null, null, null));
  }

  @PutMapping("/tenants/{tenantId}/override")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void saveOverride(@PathVariable UUID tenantId, @Valid @RequestBody TenantOverride r) {
    CurrentUser user = CurrentUser.require();
    boolean exists =
        db.jdbc()
            .sql("select exists (select 1 from tenant where id = ?)")
            .param(tenantId)
            .query(Boolean.class)
            .single();
    if (!exists) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학원을 찾을 수 없습니다.");
    }
    boolean empty =
        r.aiEnabled() == null
            && r.includedTokens() == null
            && r.overagePolicy() == null
            && r.overagePricePer1k() == null
            && r.overageCapTokens() == null
            && (r.memo() == null || r.memo().isBlank());
    if (empty) {
      db.jdbc().sql("delete from llm_tenant_quota where tenant_id = ?").param(tenantId).update();
    } else {
      db.jdbc()
          .sql(
              """
              insert into llm_tenant_quota (tenant_id, ai_enabled, included_tokens, overage_policy, overage_price_per_1k,
                                            overage_cap_tokens, memo, updated_by, updated_at)
              values (?, ?, ?, ?, ?, ?, ?, ?, now())
              on conflict (tenant_id) do update set ai_enabled = excluded.ai_enabled, included_tokens = excluded.included_tokens,
                     overage_policy = excluded.overage_policy, overage_price_per_1k = excluded.overage_price_per_1k,
                     overage_cap_tokens = excluded.overage_cap_tokens, memo = excluded.memo,
                     updated_by = excluded.updated_by, updated_at = now()
              """)
          .params(
              tenantId,
              r.aiEnabled(),
              r.includedTokens(),
              r.overagePolicy(),
              r.overagePricePer1k(),
              r.overageCapTokens(),
              r.memo() == null || r.memo().isBlank() ? null : r.memo().strip(),
              user.userId())
          .update();
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "AI_QUOTA_CHANGE",
        "TENANT",
        tenantId,
        Map.of("cleared", String.valueOf(empty)));
  }

  private static String status(AiQuota.Effective e, long used) {
    if (!e.aiEnabled()) {
      return "DISABLED";
    }
    if (AiQuota.blockReason(e, used) != null) {
      return "BLOCKED";
    }
    if (e.includedTokens() == null) {
      return "OK";
    }
    if (used >= e.includedTokens()) {
      return "LIMIT";
    }
    return used * 10 >= e.includedTokens() * 8 ? "NEAR" : "OK";
  }

  private static YearMonth parseMonth(String month) {
    if (month == null || month.isBlank()) {
      return AiQuota.currentMonth();
    }
    try {
      return YearMonth.parse(month);
    } catch (DateTimeParseException ex) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "월은 YYYY-MM 형식입니다.");
    }
  }
}
