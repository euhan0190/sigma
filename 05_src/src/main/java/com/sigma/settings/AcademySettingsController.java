package com.sigma.settings;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 (FR-AC-100, 102)·구독 (FR-AC-103~104).
 *
 * <ul>
 *   <li>학원 정보: 학원 이름·대표자·사업자번호·학원 등록번호(tenant), 기본 지점 이름·전화·주소(branch). 대표자를 비워 두면 원장 이름
 *   <li>자동 알림 규칙: notification_rule. 등원·하원 알림은 '등하원 알림' 탭(checkin_notify_setting)이 정한다
 *   <li>구독: 결제(PG) 연동 전이므로 체험 중에만 요금제를 바꿀 수 있다(한도 검사)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class AcademySettingsController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 자동 알림 규칙 (화면 순서) */
  private static final List<String[]> RULES =
      List.of(
          new String[] {"CHECK_IN", "등원 알림", "학생이 출결 등록 앱에서 등원하면 보호자에게 발송 (등하원 알림 탭에서 설정)", ""},
          new String[] {"CHECK_OUT", "하원 알림", "학생이 출결 등록 앱에서 하원하면 보호자에게 발송 (등하원 알림 탭에서 설정)", ""},
          new String[] {"ABSENT", "결석 알림", "출결에서 결석 처리하면 즉시 보호자에게 발송", ""},
          new String[] {"INVOICE_ISSUED", "청구서 발행 알림", "청구서 발행 시 결제 링크 발송", ""},
          new String[] {"INVOICE_OVERDUE", "미납 자동 독촉", "납부기한이 지나면 자동으로 독촉 메시지 발송", "3"},
          new String[] {"LESSON_REMINDER", "수업 전 리마인더", "수업 시작 전 학생·보호자에게 알림", "60"},
          new String[] {"LESSON_CANCELED", "휴강 알림", "휴강 등록 시 대상 반 보호자에게 발송", ""});

  record Profile(
      String name,
      String branch,
      String owner,
      String businessNo,
      String academyRegNo,
      String address,
      String phone,
      String planCode,
      String status) {}

  record SaveProfile(
      @NotBlank(message = "학원 이름을 입력하세요") @Size(max = 60) String name,
      @NotBlank(message = "지점 이름을 입력하세요") @Size(max = 40) String branch,
      @Size(max = 30) String owner,
      @Size(max = 20) String businessNo,
      @Size(max = 40) String academyRegNo,
      @Size(max = 200) String address,
      @Size(max = 20) String phone) {}

  record Rule(
      String code,
      String label,
      String desc,
      boolean enabled,
      String option,
      boolean managedByCheckin) {}

  record SaveRule(@NotNull String code, boolean enabled, @Min(0) @Max(1440) Integer option) {}

  record Usage(int students, Integer studentLimit, int staff, Integer staffLimit, long points) {}

  record History(String id, String period, long amount, String status, Instant paidAt) {}

  record Subscription(
      PlanCatalog.Plan plan,
      List<PlanCatalog.Plan> plans,
      String status,
      String billingCycle,
      long price,
      LocalDate currentPeriodEnd,
      String cardDisplay,
      Usage usage,
      List<History> history) {}

  record ChangePlan(@NotBlank String code) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PlanCatalog catalog;
  private final AuditLogger audit;

  AcademySettingsController(
      DataSource dataSource, AccessGuard guard, PlanCatalog catalog, AuditLogger audit) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.catalog = catalog;
    this.audit = audit;
  }

  // =====================================================================
  // 학원 정보
  // =====================================================================
  @GetMapping("/settings/profile")
  @Transactional(readOnly = true)
  Profile profile() {
    CurrentUser user = guard.read(Permission.SETTINGS_WRITE);
    return jdbc.sql(
            """
            select t.name, t.business_no, t.academy_reg_no, t.status, b.name as branch, b.address, b.phone,
                   coalesce(t.representative_name, u.name) as owner,
                   (select p.code from subscription s join plan p on p.id = s.plan_id
                     where s.tenant_id = t.id and s.status <> 'CANCELED' order by s.created_at desc limit 1) as plan_code
              from tenant t
              join branch b on b.tenant_id = t.id and b.is_default
              join user_account u on u.id = t.owner_user_id
             where t.id = ?
            """)
        .param(user.tenantId())
        .query(
            (rs, i) ->
                new Profile(
                    rs.getString("name"),
                    rs.getString("branch"),
                    rs.getString("owner"),
                    nz(rs.getString("business_no")),
                    nz(rs.getString("academy_reg_no")),
                    nz(rs.getString("address")),
                    nz(rs.getString("phone")),
                    rs.getString("plan_code"),
                    rs.getString("status")))
        .single();
  }

  @PutMapping("/settings/profile")
  @Transactional
  Profile saveProfile(@Valid @RequestBody SaveProfile r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql(
            "update tenant set name = ?, representative_name = ?, business_no = ?, academy_reg_no = ?, updated_at = now() where id = ?")
        .params(
            r.name().strip(),
            blank(r.owner()),
            blank(r.businessNo()),
            blank(r.academyRegNo()),
            user.tenantId())
        .update();
    jdbc.sql(
            "update branch set name = ?, address = ?, phone = ?, updated_at = now() where is_default")
        .params(r.branch().strip(), blank(r.address()), blank(r.phone()))
        .update();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "ACADEMY_PROFILE_CHANGE",
        "TENANT",
        user.tenantId(),
        Map.of("name", r.name().strip()));
    return profile();
  }

  // =====================================================================
  // 자동 알림 규칙
  // =====================================================================
  @GetMapping("/settings/notification-rules")
  @Transactional(readOnly = true)
  List<Rule> rules() {
    guard.read(Permission.SETTINGS_WRITE);
    Map<String, Map<String, Object>> stored = new LinkedHashMap<>();
    jdbc.sql("select event_code, enabled, options::text as options from notification_rule")
        .query()
        .listOfRows()
        .forEach(row -> stored.put((String) row.get("event_code"), row));
    String checkinChannel =
        jdbc.sql("select channel from checkin_notify_setting")
            .query(String.class)
            .optional()
            .orElse("NONE");
    List<Rule> out = new ArrayList<>();
    for (String[] def : RULES) {
      boolean checkin = def[0].startsWith("CHECK_");
      Map<String, Object> row = stored.get(def[0]);
      String option = def[3];
      if (row != null && row.get("options") != null) {
        String json = (String) row.get("options");
        String digits = json.replaceAll("[^0-9]", "");
        if (!digits.isEmpty()) {
          option = digits;
        }
      }
      boolean enabled =
          checkin
              ? !"NONE".equals(checkinChannel)
              : row != null ? (Boolean) row.get("enabled") : false;
      out.add(new Rule(def[0], def[1], def[2], enabled, option, checkin));
    }
    return out;
  }

  @PutMapping("/settings/notification-rules")
  @Transactional
  List<Rule> saveRule(@Valid @RequestBody SaveRule r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    if (RULES.stream().noneMatch(d -> d[0].equals(r.code()))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "알 수 없는 알림입니다: " + r.code());
    }
    if (r.code().startsWith("CHECK_")) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "등원·하원 알림은 학원 설정 > 등하원 알림 탭에서 발송 방법을 정합니다.");
    }
    String options =
        switch (r.code()) {
          case "INVOICE_OVERDUE" ->
              "{\"overdueDays\":" + (r.option() == null ? 3 : r.option()) + "}";
          case "LESSON_REMINDER" ->
              "{\"remindBeforeMinutes\":" + (r.option() == null ? 60 : r.option()) + "}";
          default -> "{}";
        };
    jdbc.sql(
            """
            insert into notification_rule (tenant_id, event_code, enabled, options) values (?, ?, ?, ?::jsonb)
            on conflict (tenant_id, event_code) do update set enabled = excluded.enabled, options = excluded.options, updated_at = now()
            """)
        .params(user.tenantId(), r.code(), r.enabled(), options)
        .update();
    return rules();
  }

  // =====================================================================
  // 구독
  // =====================================================================
  @GetMapping("/subscription")
  @Transactional(readOnly = true)
  Subscription subscription() {
    CurrentUser user = guard.read(Permission.SUBSCRIPTION_MANAGE);
    Map<String, Object> s =
        jdbc
            .sql(
                """
                select s.id, p.code, s.status, s.billing_cycle, s.price, s.current_period_end, s.card_display
                  from subscription s join plan p on p.id = s.plan_id
                 where s.status <> 'CANCELED' order by s.created_at desc limit 1
                """)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "구독 정보가 없습니다."));
    List<PlanCatalog.Plan> plans = catalog.plans();
    PlanCatalog.Plan plan =
        plans.stream().filter(p -> p.code().equals(s.get("code"))).findFirst().orElseThrow();
    int students =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Integer.class)
            .single();
    int staff =
        jdbc.sql(
                """
                select count(*) from tenant_member m join tenant_role r on r.id = m.role_id
                 where m.status = 'ACTIVE' and r.code not in ('GUARDIAN', 'STUDENT', 'KIOSK')
                """)
            .query(Integer.class)
            .single();
    long points =
        jdbc.sql(
                "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
            .query(Long.class)
            .single();
    List<History> history =
        jdbc.sql(
                """
                select id, period_start, total_amount, status, paid_at from subscription_invoice
                 order by period_start desc limit 12
                """)
            .query(
                (rs, i) ->
                    new History(
                        rs.getString("id"),
                        rs.getTimestamp("period_start")
                            .toInstant()
                            .atZone(KST)
                            .toLocalDate()
                            .toString()
                            .substring(0, 7)
                            .replace('-', '.'),
                        rs.getLong("total_amount"),
                        rs.getString("status"),
                        rs.getTimestamp("paid_at") instanceof Timestamp ts ? ts.toInstant() : null))
            .list();
    Timestamp end = (Timestamp) s.get("current_period_end");
    return new Subscription(
        plan,
        plans,
        (String) s.get("status"),
        (String) s.get("billing_cycle"),
        ((Number) s.get("price")).longValue(),
        end == null ? null : end.toInstant().atZone(KST).toLocalDate(),
        (String) s.get("card_display"),
        new Usage(students, plan.limit("STUDENT_LIMIT"), staff, plan.limit("STAFF_LIMIT"), points),
        history);
  }

  /** 체험 중 요금제 변경 (PG 연동 전). 새 요금제 한도를 넘으면 바꿀 수 없다 */
  @PostMapping("/subscription/change")
  @Transactional
  Subscription changePlan(@Valid @RequestBody ChangePlan r) {
    CurrentUser user = guard.write(Permission.SUBSCRIPTION_MANAGE);
    PlanCatalog.Plan target =
        catalog.plans().stream()
            .filter(p -> p.code().equals(r.code()))
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "요금제를 찾을 수 없습니다."));
    String status =
        jdbc.sql(
                "select status from subscription where status <> 'CANCELED' order by created_at desc limit 1")
            .query(String.class)
            .single();
    if (!"TRIAL".equals(status)) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "결제(PG) 연동 전이라 이용 중인 구독은 화면에서 바꿀 수 없습니다. 고객센터로 문의하세요.");
    }
    int students =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Integer.class)
            .single();
    Integer limit = target.limit("STUDENT_LIMIT");
    if (limit != null && students > limit) {
      throw new BusinessException(
          ErrorCode.STUDENT_LIMIT_EXCEEDED,
          "재원생 " + students + "명이 " + target.name() + " 한도(" + limit + "명)를 넘어 변경할 수 없습니다.");
    }
    jdbc.sql(
            """
            update subscription set plan_id = ?, price = ?, updated_at = now()
             where id = (select id from subscription where status <> 'CANCELED' order by created_at desc limit 1)
            """)
        .params(target.id(), target.monthlyPrice())
        .update();
    for (java.util.UUID member :
        jdbc.sql("select id from tenant_member").query(java.util.UUID.class).list()) {
      guard.evict(member);
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SUBSCRIPTION_PLAN_CHANGE",
        "TENANT",
        user.tenantId(),
        Map.of("plan", target.code(), "status", status));
    return subscription();
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
