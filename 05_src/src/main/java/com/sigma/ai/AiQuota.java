package com.sigma.ai;

import com.sigma.shared.db.PlatformDb;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 학원별 AI 사용량 한도 (요금제 기본값 + 학원 예외). 사용량은 KST 달력 월에 운영사 공용 키로 부른 {@code llm_usage_log} 토큰(입력+출력) 합이다.
 * 학원 자체 키 사용은 한도·과금에 넣지 않는다.
 *
 * <ul>
 *   <li>BLOCK: 포함 토큰을 다 쓰면 그달은 더 쓸 수 없다
 *   <li>CHARGE: 포함 토큰을 넘으면 1K 토큰당 단가로 초과 금액이 쌓인다. 상한이 있으면 포함+상한에서 멈춘다
 * </ul>
 */
@Component
class AiQuota {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /**
   * 학원에 적용되는 값
   *
   * @param includedTokens null = 무제한
   * @param overageCapTokens null = 상한 없음
   */
  record Effective(
      boolean aiEnabled,
      Long includedTokens,
      String overagePolicy,
      BigDecimal overagePricePer1k,
      Long overageCapTokens,
      String planCode,
      String planName,
      boolean hasOverride) {}

  private final PlatformDb db;

  AiQuota(PlatformDb db) {
    this.db = db;
  }

  Effective effective(UUID tenantId) {
    return db.jdbc()
        .sql(
            """
            select p.code, p.name,
                   coalesce(t.ai_enabled, q.ai_enabled, false) as ai_enabled,
                   case when t.included_tokens is not null then t.included_tokens else q.included_tokens end as included,
                   coalesce(t.overage_policy, q.overage_policy, 'BLOCK') as policy,
                   coalesce(t.overage_price_per_1k, q.overage_price_per_1k, 0) as price,
                   case when t.overage_cap_tokens is not null then t.overage_cap_tokens else q.overage_cap_tokens end as cap,
                   t.tenant_id is not null as has_override
              from tenant tn
              left join lateral (select s.plan_id from subscription s where s.tenant_id = tn.id and s.status <> 'CANCELED'
                                  order by s.current_period_end desc limit 1) s on true
              left join plan p on p.id = s.plan_id
              left join llm_plan_quota q on q.plan_id = s.plan_id
              left join llm_tenant_quota t on t.tenant_id = tn.id
             where tn.id = ?
            """)
        .param(tenantId)
        .query(
            (rs, i) ->
                new Effective(
                    rs.getBoolean("ai_enabled"),
                    (Long) rs.getObject("included", Long.class),
                    rs.getString("policy"),
                    rs.getBigDecimal("price"),
                    (Long) rs.getObject("cap", Long.class),
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getBoolean("has_override")))
        .optional()
        .orElse(new Effective(false, 0L, "BLOCK", BigDecimal.ZERO, null, null, null, false));
  }

  long usedTokens(UUID tenantId, YearMonth month) {
    return db.jdbc()
        .sql(
            "select coalesce(sum(input_tokens + output_tokens), 0) from llm_usage_log where tenant_id = ? and key_source = 'PLATFORM' and created_at >= ? and created_at < ?")
        .params(tenantId, start(month), start(month.plusMonths(1)))
        .query(Long.class)
        .single();
  }

  /** 이번 달 더 쓸 수 없으면 그 사유, 쓸 수 있으면 null */
  static String blockReason(Effective e, long used) {
    if (!e.aiEnabled()) {
      return "이 학원은 AI 문제 생성을 쓸 수 없습니다(요금제). 운영사에 문의하세요.";
    }
    if (e.includedTokens() == null) {
      return null;
    }
    if ("BLOCK".equals(e.overagePolicy()) && used >= e.includedTokens()) {
      return "이번 달 AI 사용량(" + (e.includedTokens() / 1000) + "K 토큰)을 모두 썼습니다. 다음 달 1일에 초기화됩니다.";
    }
    if ("CHARGE".equals(e.overagePolicy())
        && e.overageCapTokens() != null
        && used >= e.includedTokens() + e.overageCapTokens()) {
      return "이번 달 AI 초과 사용 상한에 도달했습니다. 운영사에 문의하세요.";
    }
    return null;
  }

  static long overageTokens(Effective e, long used) {
    return e.includedTokens() == null ? 0 : Math.max(0, used - e.includedTokens());
  }

  /** 초과 청구 예정 금액(원, 올림). BLOCK 정책은 0 */
  static long overageCharge(Effective e, long used) {
    if (!"CHARGE".equals(e.overagePolicy())) {
      return 0;
    }
    return BigDecimal.valueOf(overageTokens(e, used))
        .multiply(e.overagePricePer1k())
        .divide(BigDecimal.valueOf(1000), 0, RoundingMode.CEILING)
        .longValue();
  }

  static Timestamp start(YearMonth month) {
    return Timestamp.from(month.atDay(1).atStartOfDay(KST).toInstant());
  }

  static YearMonth currentMonth() {
    return YearMonth.from(Instant.now().atZone(KST));
  }
}
