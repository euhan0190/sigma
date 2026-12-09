package com.sigma.messaging.platform;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 > 메시지 포인트: 학원별 메시지 포인트 잔액·내역, 1건당 차감 포인트, 공용 알림톡 채널 사용 허용.
 *
 * <ul>
 *   <li>/api/v1/platform/message-points/prices : 기본 단가 (알림톡·SMS·LMS 1건당 포인트)
 *   <li>/api/v1/platform/message-points/tenants : 학원별 잔액·이번 달 사용·공용 채널 허용·학원별 단가
 *   <li>/api/v1/platform/tenants/{id}/message-policy : 학원별 공용 채널 허용·단가
 *   <li>/api/v1/platform/tenants/{id}/message-points (GET) : 포인트 내역. 충전·차감(POST)은 {@link
 *       MessagingAdminController}
 * </ul>
 *
 * <p>단가·충전은 최고 관리자·재무만 바꾼다.
 */
@RestController
class MessagePointAdminController {

  /** 1건당 차감 포인트 */
  record Prices(
      @NotNull @Min(0) @Max(1000) Integer alimtalk,
      @NotNull @Min(0) @Max(1000) Integer sms,
      @NotNull @Min(0) @Max(1000) Integer lms) {}

  /** 학원별 단가. null이면 기본 단가 */
  record TenantPrices(
      @Min(0) @Max(1000) Integer alimtalk,
      @Min(0) @Max(1000) Integer sms,
      @Min(0) @Max(1000) Integer lms) {}

  record PricesView(Prices prices, Instant updatedAt) {}

  /**
   * @param channelStatus 학원 카카오톡 채널 상태 (CONNECTED면 학원 채널로 보낸다)
   * @param useSharedChannel 학원 채널이 없을 때 공용 알림톡 채널 사용 허용
   * @param prices 학원별 단가 (각 값이 null이면 기본 단가)
   */
  record TenantPoints(
      UUID tenantId,
      String tenantName,
      String planCode,
      String tenantStatus,
      long balance,
      long usedThisMonth,
      long chargedThisMonth,
      String channelStatus,
      String channelId,
      boolean useSharedChannel,
      TenantPrices prices,
      Instant lastUsedAt) {}

  record SavePolicy(@NotNull Boolean useSharedChannel, @NotNull @Valid TenantPrices prices) {}

  record LedgerRow(
      UUID id,
      String type,
      long amount,
      long balanceAfter,
      String refType,
      String memo,
      Instant createdAt) {}

  record Ledger(long balance, List<LedgerRow> rows) {}

  private final PlatformDb db;
  private final AuditLogger audit;

  MessagePointAdminController(PlatformDb db, AuditLogger audit) {
    this.db = db;
    this.audit = audit;
  }

  @GetMapping("/api/v1/platform/message-points/prices")
  PricesView prices() {
    Map<String, Object> p =
        db.jdbc()
            .sql("select alimtalk, sms, lms, updated_at from message_point_price where id = 1")
            .query()
            .singleRow();
    return new PricesView(
        new Prices(
            ((Number) p.get("alimtalk")).intValue(),
            ((Number) p.get("sms")).intValue(),
            ((Number) p.get("lms")).intValue()),
        instant(p.get("updated_at")));
  }

  @PreAuthorize("hasAnyRole('OP_SUPER_ADMIN', 'OP_FINANCE')")
  @PutMapping("/api/v1/platform/message-points/prices")
  PricesView savePrices(@Valid @RequestBody Prices r) {
    CurrentUser user = CurrentUser.require();
    db.jdbc()
        .sql(
            "update message_point_price set alimtalk = ?, sms = ?, lms = ?, updated_by = ?, updated_at = now() where id = 1")
        .params(r.alimtalk(), r.sms(), r.lms(), user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "MESSAGE_POINT_PRICE",
        "MESSAGING",
        null,
        Map.of("alimtalk", r.alimtalk(), "sms", r.sms(), "lms", r.lms()));
    return prices();
  }

  @GetMapping("/api/v1/platform/message-points/tenants")
  List<TenantPoints> tenants() {
    return db.jdbc()
        .sql(
            """
            select t.id, t.name, t.status as tenant_status, p.code as plan_code,
                   coalesce(c.status, 'NOT_REGISTERED') as channel_status, c.channel_id,
                   coalesce(c.use_shared_channel, true) as use_shared,
                   c.point_cost_alimtalk, c.point_cost_sms, c.point_cost_lms,
                   coalesce((select balance_after from message_point_ledger l where l.tenant_id = t.id
                              order by created_at desc, id desc limit 1), 0) as balance,
                   coalesce((select -sum(amount) from message_point_ledger l where l.tenant_id = t.id and l.type in ('USE', 'REFUND')
                              and l.ref_type = 'MESSAGE_SEND' and l.created_at >= date_trunc('month', now())), 0) as used_month,
                   coalesce((select sum(amount) from message_point_ledger l where l.tenant_id = t.id and l.type in ('CHARGE', 'GRANT')
                              and l.created_at >= date_trunc('month', now())), 0) as charged_month,
                   (select max(created_at) from message_point_ledger l where l.tenant_id = t.id and l.type = 'USE'
                      and l.ref_type = 'MESSAGE_SEND') as last_used
              from tenant t
              left join tenant_messaging_channel c on c.tenant_id = t.id
              left join subscription s on s.tenant_id = t.id and s.status <> 'CANCELED'
              left join plan p on p.id = s.plan_id
             where t.status <> 'CANCELED'
             order by t.name
            """)
        .query(
            (rs, i) ->
                new TenantPoints(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("plan_code"),
                    rs.getString("tenant_status"),
                    rs.getLong("balance"),
                    rs.getLong("used_month"),
                    rs.getLong("charged_month"),
                    rs.getString("channel_status"),
                    rs.getString("channel_id"),
                    rs.getBoolean("use_shared"),
                    new TenantPrices(
                        rs.getObject("point_cost_alimtalk", Integer.class),
                        rs.getObject("point_cost_sms", Integer.class),
                        rs.getObject("point_cost_lms", Integer.class)),
                    instant(rs.getTimestamp("last_used"))))
        .list();
  }

  /** 공용 알림톡 채널 허용과 학원별 단가. 단가를 바꾸는 것은 최고 관리자·재무만 */
  @PutMapping("/api/v1/platform/tenants/{tenantId}/message-policy")
  void savePolicy(@PathVariable UUID tenantId, @Valid @RequestBody SavePolicy r) {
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
    Map<String, Object> before =
        db
            .jdbc()
            .sql(
                "select point_cost_alimtalk, point_cost_sms, point_cost_lms from tenant_messaging_channel where tenant_id = ?")
            .param(tenantId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElse(Map.of());
    TenantPrices p = r.prices();
    boolean priceChanged =
        !Objects.equals(before.get("point_cost_alimtalk"), p.alimtalk())
            || !Objects.equals(before.get("point_cost_sms"), p.sms())
            || !Objects.equals(before.get("point_cost_lms"), p.lms());
    if (priceChanged && !List.of("SUPER_ADMIN", "FINANCE").contains(user.operatorRole())) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "건당 포인트는 최고 관리자·재무 담당자만 바꿀 수 있습니다.");
    }
    db.jdbc()
        .sql(
            """
            insert into tenant_messaging_channel (tenant_id, use_shared_channel, point_cost_alimtalk, point_cost_sms, point_cost_lms,
                                                  updated_by, updated_at)
            values (?, ?, ?, ?, ?, ?, now())
            on conflict (tenant_id) do update set use_shared_channel = excluded.use_shared_channel,
                   point_cost_alimtalk = excluded.point_cost_alimtalk, point_cost_sms = excluded.point_cost_sms,
                   point_cost_lms = excluded.point_cost_lms, updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(tenantId, r.useSharedChannel(), p.alimtalk(), p.sms(), p.lms(), user.userId())
        .update();
    Map<String, Object> detail = new HashMap<>();
    detail.put("useSharedChannel", r.useSharedChannel());
    detail.put("alimtalk", String.valueOf(p.alimtalk()));
    detail.put("sms", String.valueOf(p.sms()));
    detail.put("lms", String.valueOf(p.lms()));
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "MESSAGE_POLICY_CHANGE",
        "TENANT",
        tenantId,
        detail);
  }

  @GetMapping("/api/v1/platform/tenants/{tenantId}/message-points")
  Ledger ledger(@PathVariable UUID tenantId) {
    List<LedgerRow> rows =
        db.jdbc()
            .sql(
                """
                select id, type, amount, balance_after, ref_type, memo, created_at
                  from message_point_ledger where tenant_id = ?
                 order by created_at desc, id desc limit 100
                """)
            .param(tenantId)
            .query(
                (rs, i) ->
                    new LedgerRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("type"),
                        rs.getLong("amount"),
                        rs.getLong("balance_after"),
                        rs.getString("ref_type"),
                        rs.getString("memo"),
                        instant(rs.getTimestamp("created_at"))))
            .list();
    return new Ledger(rows.isEmpty() ? 0 : rows.getFirst().balanceAfter(), rows);
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
