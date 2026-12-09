package com.sigma.billing.invoice;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.shared.jobs.MaintenanceJob;
import com.sigma.support.ApiClient;
import com.sigma.support.CapturingMailSender;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.context.WebApplicationContext;

/** 자동 청구(지정일)·자동 미납 안내(N일 경과, M일 간격)·정리 배치 (FR-AC-061, 064, T-009). */
class BillingAutomationIT extends IntegrationTestSupport {

  private static final String SETTINGS = "/api/v1/academy/settings/billing-automation";

  @Autowired WebApplicationContext context;
  @Autowired CapturingMailSender mail;
  @Autowired BillingAutomation automation;
  @Autowired MaintenanceJob maintenance;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;
  private UUID tenantId;
  private UUID studentId;

  @AfterEach
  void drainQueue() {
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String email = "auto-" + suffix + "@test.example";
    var verification =
        api.post(
            "/api/v1/public/signup/verification",
            null,
            Map.of("channel", "EMAIL", "target", email));
    List<String> termIds =
        api.get("/api/v1/public/terms", null).json("$[?(@.required == true)].id");
    var signup =
        api.post(
            "/api/v1/public/signup",
            null,
            Map.of(
                "verificationId",
                verification.json("$.verificationId"),
                "verificationCode",
                mail.lastCodeFor(email),
                "loginId",
                "auto" + suffix,
                "password",
                "secret-1234-ab",
                "name",
                "자동원장",
                "email",
                email,
                "academy",
                Map.of("name", "자동청구학원 " + suffix),
                "agreements",
                termIds.stream().map(id -> Map.of("termsId", id, "agreed", true)).toList()));
    assertThat(signup.status()).as(signup.body()).isEqualTo(201);
    owner = signup.json("$.accessToken");
    tenantId = UUID.fromString(api.get("/api/v1/auth/me", owner).json("$.tenant.id"));
    var student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "자동" + suffix.substring(0, 4),
                "grade",
                "중1",
                "guardian",
                Map.of(
                    "name",
                    "보호자",
                    "phone",
                    "010-0007-" + (1000 + Math.abs(suffix.hashCode() % 9000))),
                "tuitions",
                List.of(Map.of("name", "교재비", "amount", 50000))));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    studentId = UUID.fromString(student.json("$.id"));
  }

  private Map<String, Object> settings(Map<String, Object> changes) {
    Map<String, Object> s = new HashMap<>(api.get(SETTINGS, owner).json("$.settings"));
    s.putAll(changes);
    var saved = api.put(SETTINGS, owner, s);
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    return saved.json("$.settings");
  }

  private long invoices() {
    return platformDb
        .jdbc()
        .sql("select count(*) from invoice where student_id = ?")
        .param(studentId)
        .query(Long.class)
        .single();
  }

  @Test
  @DisplayName("기본은 꺼짐. 켜면 지정일에만 청구서를 만들고, 같은 날 다시 돌려도 한 번만 만든다")
  void autoInvoiceOnDay() {
    var initial = api.get(SETTINGS, owner);
    assertThat((Boolean) initial.json("$.settings.autoInvoice")).isFalse();
    assertThat(api.put(SETTINGS, owner, Map.of("invoiceDay", 40)).status()).isEqualTo(400);

    LocalDate base = YearMonth.now(ZoneId.of("Asia/Seoul")).atDay(1);
    // 꺼져 있으면 지정일이어도 만들지 않는다
    automation.runInvoices(base.withDayOfMonth(2));
    assertThat(invoices()).isZero();

    settings(Map.of("autoInvoice", true, "invoiceDay", 3, "dueDays", 5, "sendOnCreate", false));
    automation.runInvoices(base.withDayOfMonth(4)); // 지정일이 아님
    assertThat(invoices()).isZero();

    Map<String, Object> detail = automation.runInvoices(base.withDayOfMonth(3));
    assertThat(detail).containsKey(tenantId.toString());
    assertThat(invoices()).isEqualTo(1);
    Map<String, Object> inv =
        platformDb
            .jdbc()
            .sql(
                "select billing_month, due_date, total_amount, status, created_by from invoice where student_id = ?")
            .param(studentId)
            .query()
            .singleRow();
    assertThat(inv.get("due_date").toString()).isEqualTo(base.withDayOfMonth(8).toString());
    assertThat(((Number) inv.get("total_amount")).longValue()).isEqualTo(50000);
    assertThat(inv.get("status")).isEqualTo("UNPAID");
    assertThat(inv.get("created_by")).as("학원 원장 이름으로 만든다").isNotNull();

    // 같은 날 다시: 실행 기록 때문에 건너뛴다
    assertThat(automation.runInvoices(base.withDayOfMonth(3))).isNull();
    assertThat(invoices()).isEqualTo(1);
    assertThat(api.get(SETTINGS, owner).json("$.lastInvoiceRun").toString())
        .isEqualTo(base.withDayOfMonth(3).toString());
  }

  @Test
  @DisplayName("미납 안내: 기한이 N일 지난 학생에게 보내고, M일 안에는 다시 보내지 않는다")
  void autoRemind() {
    LocalDate base = YearMonth.now(ZoneId.of("Asia/Seoul")).atDay(1);
    settings(
        Map.of(
            "autoInvoice", true,
            "invoiceDay", 10,
            "dueDays", 0,
            "sendOnCreate", false,
            "autoRemind", true,
            "remindAfterDays", 2,
            "remindEveryDays", 7));
    automation.runInvoices(base.withDayOfMonth(10));
    assertThat(invoices()).isEqualTo(1);

    // 기한(10일) + 1일: 아직 아님
    automation.runReminders(base.withDayOfMonth(11));
    assertThat(lastReminded()).isNull();
    // 기한 + 2일: 보낸다
    Map<String, Object> detail = automation.runReminders(base.withDayOfMonth(12));
    assertThat(detail.get(tenantId.toString()).toString()).contains("sent=1");
    assertThat(lastReminded()).isNotNull();
    // 다음 날: 7일이 안 지나 보내지 않는다
    Map<String, Object> next = automation.runReminders(base.withDayOfMonth(13));
    assertThat(next).doesNotContainKey(tenantId.toString());
  }

  private Object lastReminded() {
    return platformDb
        .jdbc()
        .sql("select max(last_reminded_at) as v from invoice where student_id = ?")
        .param(studentId)
        .query()
        .singleRow()
        .get("v");
  }

  @Test
  @DisplayName("정리 배치: 다음 달 감사 로그 파티션을 만들고, 오래된 멱등 키를 지운다")
  void maintenance() {
    platformDb
        .jdbc()
        .sql(
            "insert into idempotency_key (scope, key, request_hash, state, created_at) values ('u:test', ?, 'h', 'DONE', now() - interval '25 hours')")
        .param(UUID.randomUUID().toString())
        .update();
    LocalDate today = LocalDate.of(2040, 1, 15);
    Map<String, Object> detail = maintenance.runFor(today);
    assertThat(detail).isNotNull();
    assertThat(((Number) detail.get("idempotencyKeysDeleted")).intValue()).isPositive();
    assertThat(
            platformDb
                .jdbc()
                .sql("select to_regclass('audit_log_204002') is not null")
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(maintenance.runFor(today)).as("하루 한 번").isNull();
    // 새 파티션에도 감사 로그가 들어간다
    platformDb
        .jdbc()
        .sql(
            "insert into audit_log (actor_type, action, created_at) values ('SYSTEM', 'TEST', '2040-02-10')")
        .update();
    assertThat(
            platformDb
                .jdbc()
                .sql("select count(*) from audit_log_204002")
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }
}
