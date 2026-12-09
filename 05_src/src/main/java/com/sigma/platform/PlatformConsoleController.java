package com.sigma.platform;

import com.sigma.settings.PlanCatalog;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 (FR-PA-001~012): 운영 현황, 학원(테넌트) 목록·상태 변경, 요금제 가격.
 *
 * <ul>
 *   <li>월 반복 매출(MRR)은 이용 중·결제 확인 필요 상태 구독의 월 환산 가격 합이다(체험·정지·해지 제외)
 *   <li>요금제 가격을 바꿔도 기존 구독 가격은 그대로다(FR-PA-011). 새 가입·변경부터 적용
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/platform")
class PlatformConsoleController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final List<String> STATUSES =
      List.of("ACTIVE", "TRIAL", "PAST_DUE", "SUSPENDED", "CANCELED");
  private static final String TENANT_ROWS =
      """
      select t.id, t.name, t.status, t.created_at, u.name as owner, b.address,
             p.code as plan_code, s.status as sub_status, s.price, s.billing_cycle,
             (select count(*) from student st where st.tenant_id = t.id and st.status = 'ENROLLED') as students,
             (select max(x.last_login_at) from tenant_member m join user_account x on x.id = m.user_id where m.tenant_id = t.id) as last_active
        from tenant t
        join user_account u on u.id = t.owner_user_id
        left join branch b on b.tenant_id = t.id and b.is_default
        left join lateral (select * from subscription s where s.tenant_id = t.id and s.status <> 'CANCELED'
                            order by s.created_at desc limit 1) s on true
        left join plan p on p.id = s.plan_id
      """;

  record TenantRow(
      UUID id,
      String name,
      String owner,
      String region,
      String planCode,
      String status,
      int students,
      long mrr,
      LocalDate joinedOn,
      Instant lastActiveAt) {}

  record StatusCount(String status, int count) {}

  record PlanCount(String plan, int count, long mrr) {}

  record MrrPoint(String month, long mrr, long newMrr, long churnedMrr) {}

  record Dashboard(
      long mrr,
      long arr,
      double mrrGrowth,
      int tenants,
      List<StatusCount> byStatus,
      List<PlanCount> byPlan,
      double churnRate,
      List<MrrPoint> mrrSeries,
      List<TenantRow> pastDue,
      int totalStudents,
      List<TenantRow> recent) {}

  record StatusChange(
      @NotNull @Pattern(regexp = "ACTIVE|TRIAL|PAST_DUE|SUSPENDED|CANCELED") String status) {}

  record PriceChange(
      @Min(0) @Max(100_000_000) Long monthlyPrice, @Min(0) @Max(1_000_000_000) Long yearlyPrice) {}

  private final PlatformDb db;
  private final PlanCatalog catalog;
  private final AuditLogger audit;

  PlatformConsoleController(PlatformDb db, PlanCatalog catalog, AuditLogger audit) {
    this.db = db;
    this.catalog = catalog;
    this.audit = audit;
  }

  @GetMapping("/tenants")
  List<TenantRow> tenants() {
    return db.jdbc()
        .sql(TENANT_ROWS + " order by t.created_at desc")
        .query((rs, i) -> row(rs))
        .list();
  }

  @PutMapping("/tenants/{id}/status")
  void changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
    CurrentUser user = CurrentUser.require();
    db.transaction()
        .executeWithoutResult(
            tx -> {
              String before =
                  db.jdbc()
                      .sql("select status from tenant where id = ? for update")
                      .param(id)
                      .query(String.class)
                      .optional()
                      .orElseThrow(
                          () -> new BusinessException(ErrorCode.NOT_FOUND, "학원을 찾을 수 없습니다."));
              db.jdbc()
                  .sql(
                      "update tenant set status = ?, canceled_at = case when ? = 'CANCELED' then now() else null end, updated_at = now() where id = ?")
                  .params(r.status(), r.status(), id)
                  .update();
              db.jdbc()
                  .sql(
                      "insert into tenant_status_history (tenant_id, from_status, to_status, reason, changed_by) values (?, ?, ?, ?, ?)")
                  .params(id, before, r.status(), "운영 콘솔에서 변경", user.userId())
                  .update();
            });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        id,
        "TENANT_STATUS_CHANGE",
        "TENANT",
        id,
        Map.of("status", r.status()));
  }

  @GetMapping("/plans")
  List<PlanCatalog.Plan> plans() {
    Map<String, Integer> subscribers = new HashMap<>();
    db.jdbc()
        .sql(
            """
            select p.code, count(*) as n from subscription s join plan p on p.id = s.plan_id join tenant t on t.id = s.tenant_id
             where s.status <> 'CANCELED' and t.status <> 'CANCELED' group by p.code
            """)
        .query()
        .listOfRows()
        .forEach(
            row -> subscribers.put((String) row.get("code"), ((Number) row.get("n")).intValue()));
    return catalog.plans().stream()
        .map(
            p ->
                new PlanCatalog.Plan(
                    p.id(),
                    p.code(),
                    p.name(),
                    p.monthlyPrice(),
                    p.yearlyPrice(),
                    p.features(),
                    subscribers.getOrDefault(p.code(), 0)))
        .toList();
  }

  @PutMapping("/plans/{code}")
  void updatePrice(@PathVariable String code, @Valid @RequestBody PriceChange r) {
    CurrentUser user = CurrentUser.require();
    int n =
        db.jdbc()
            .sql(
                """
                update plan set monthly_price = coalesce(?, monthly_price), yearly_price = coalesce(?, yearly_price),
                       updated_at = now() where code = ?
                """)
            .params(r.monthlyPrice(), r.yearlyPrice(), code)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "요금제를 찾을 수 없습니다.");
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "PLAN_PRICE_CHANGE",
        "PLAN",
        null,
        Map.of(
            "plan",
            code,
            "monthly",
            String.valueOf(r.monthlyPrice()),
            "yearly",
            String.valueOf(r.yearlyPrice())));
  }

  @GetMapping("/dashboard")
  Dashboard dashboard() {
    List<TenantRow> tenants = tenants();
    long mrr = tenants.stream().mapToLong(TenantRow::mrr).sum();
    List<StatusCount> byStatus =
        STATUSES.stream()
            .map(
                s ->
                    new StatusCount(
                        s, (int) tenants.stream().filter(t -> t.status().equals(s)).count()))
            .toList();
    List<PlanCount> byPlan = new ArrayList<>();
    for (PlanCatalog.Plan p : catalog.plans()) {
      List<TenantRow> mine =
          tenants.stream()
              .filter(t -> p.code().equals(t.planCode()) && !"CANCELED".equals(t.status()))
              .toList();
      byPlan.add(
          new PlanCount(p.name(), mine.size(), mine.stream().mapToLong(TenantRow::mrr).sum()));
    }
    List<MrrPoint> series = mrrSeries();
    MrrPoint last = series.getLast();
    MrrPoint prev = series.get(series.size() - 2);
    return new Dashboard(
        mrr,
        mrr * 12,
        prev.mrr() == 0 ? 0 : Math.round(1000.0 * (last.mrr() - prev.mrr()) / prev.mrr()) / 10.0,
        tenants.size(),
        byStatus,
        byPlan,
        prev.mrr() == 0 ? 0 : Math.round(1000.0 * last.churnedMrr() / prev.mrr()) / 10.0,
        series,
        tenants.stream().filter(t -> "PAST_DUE".equals(t.status())).toList(),
        tenants.stream().mapToInt(TenantRow::students).sum(),
        tenants.stream().limit(6).toList());
  }

  /** 최근 12개월 MRR: 월말 기준 이용 중 구독의 월 환산 가격 합, 그 달 새로 생긴·해지된 구독 */
  private List<MrrPoint> mrrSeries() {
    List<MrrPoint> out = new ArrayList<>();
    YearMonth now = YearMonth.now(KST);
    for (int i = 11; i >= 0; i--) {
      YearMonth ym = now.minusMonths(i);
      var start = ym.atDay(1).atStartOfDay(KST).toOffsetDateTime();
      var end = ym.plusMonths(1).atDay(1).atStartOfDay(KST).toOffsetDateTime();
      Map<String, Object> row =
          db.jdbc()
              .sql(
                  """
                  select coalesce(sum(m) filter (where created_at < ? and (canceled_at is null or canceled_at >= ?)), 0) as mrr,
                         coalesce(sum(m) filter (where created_at >= ? and created_at < ?), 0) as new_mrr,
                         coalesce(sum(m) filter (where canceled_at >= ? and canceled_at < ?), 0) as churned
                    from (select created_at, canceled_at,
                                 case when billing_cycle = 'YEARLY' then price / 12 else price end as m
                            from subscription where status in ('ACTIVE', 'PAST_DUE', 'CANCELED')) x
                  """)
              .params(end, end, start, end, start, end)
              .query()
              .singleRow();
      out.add(
          new MrrPoint(
              ym.toString(),
              ((Number) row.get("mrr")).longValue(),
              ((Number) row.get("new_mrr")).longValue(),
              ((Number) row.get("churned")).longValue()));
    }
    return out;
  }

  private static TenantRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
    String subStatus = rs.getString("sub_status");
    long price = rs.getLong("price");
    boolean paying = "ACTIVE".equals(subStatus) || "PAST_DUE".equals(subStatus);
    long mrr = !paying ? 0 : "YEARLY".equals(rs.getString("billing_cycle")) ? price / 12 : price;
    String address = rs.getString("address");
    String region = "-";
    if (address != null && !address.isBlank()) {
      String[] parts = address.split("\\s+");
      region = parts.length >= 2 ? shortCity(parts[0]) + " " + parts[1] : parts[0];
    }
    return new TenantRow(
        rs.getObject("id", UUID.class),
        rs.getString("name"),
        rs.getString("owner"),
        region,
        rs.getString("plan_code"),
        rs.getString("status"),
        rs.getInt("students"),
        mrr,
        rs.getTimestamp("created_at").toInstant().atZone(KST).toLocalDate(),
        rs.getTimestamp("last_active") instanceof Timestamp ts ? ts.toInstant() : null);
  }

  private static String shortCity(String city) {
    return city.replace("특별시", "").replace("광역시", "").replace("특별자치시", "").replace("특별자치도", "");
  }
}
