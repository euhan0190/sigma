package com.sigma.billing.invoice;

import com.sigma.shared.jobs.JobRuns;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import com.sigma.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 자동 청구·자동 미납 안내 (FR-AC-061 지정일 일괄 청구, FR-AC-064 N일 경과 자동 독촉).
 *
 * <ul>
 *   <li>학원 설정 > 수납 알림에서 켠다. 기본은 꺼짐
 *   <li>자동 청구: 매월 지정일 09시 이후, 이번 달(또는 다음 달) 청구서를 재원생에게 만든다. 이미 청구한 학생은 건너뛴다(화면의 일괄 청구와 같음)
 *   <li>자동 미납 안내: 매일 10시 이후, 납부기한이 N일 지났고 마지막 안내 후 M일이 지난 학생의 보호자에게 보낸다
 *   <li>밤(21시~09시)에는 보내지 않는다. 정지·해지 학원은 하지 않는다. 학원 원장 이름으로 실행된다
 * </ul>
 */
@RestController
class BillingAutomation {

  private static final Logger log = LoggerFactory.getLogger(BillingAutomation.class);
  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  static final String INVOICE_JOB = "billing.auto-invoice";
  static final String REMIND_JOB = "billing.auto-remind";
  static final int INVOICE_HOUR = 9;
  static final int REMIND_HOUR = 10;
  static final int LAST_HOUR = 20;

  record Settings(
      boolean autoInvoice,
      @Min(1) @Max(value = 28, message = "청구일은 1~28일입니다") int invoiceDay,
      @NotNull @Pattern(regexp = "CURRENT|NEXT") String targetMonth,
      @Min(0) @Max(value = 60, message = "납부기한은 청구일로부터 0~60일입니다") int dueDays,
      boolean sendOnCreate,
      boolean autoRemind,
      @Min(1) @Max(value = 60, message = "기한 경과일은 1~60일입니다") int remindAfterDays,
      @Min(1) @Max(value = 30, message = "다시 보내는 간격은 1~30일입니다") int remindEveryDays) {

    static final Settings DEFAULT = new Settings(false, 1, "CURRENT", 7, true, false, 3, 7);
  }

  record View(Settings settings, LocalDate lastInvoiceRun, LocalDate lastRemindRun) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final InvoiceController invoices;
  private final JobRuns runs;
  private final TransactionTemplate tx;

  BillingAutomation(
      DataSource dataSource,
      AccessGuard guard,
      InvoiceController invoices,
      JobRuns runs,
      PlatformTransactionManager transactionManager) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.invoices = invoices;
    this.runs = runs;
    this.tx = new TransactionTemplate(transactionManager);
  }

  // =====================================================================
  // 설정 (학원 설정 > 수납 알림)
  // =====================================================================
  @GetMapping("/api/v1/academy/settings/billing-automation")
  @Transactional(readOnly = true)
  View get() {
    guard.read(Permission.BILLING_READ);
    return view();
  }

  @PutMapping("/api/v1/academy/settings/billing-automation")
  @Transactional
  View save(@Valid @RequestBody Settings s) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    jdbc.sql(
            """
            insert into billing_automation (tenant_id, auto_invoice, invoice_day, target_month, due_days, send_on_create,
                                            auto_remind, remind_after_days, remind_every_days, updated_by, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
            on conflict (tenant_id) do update set auto_invoice = excluded.auto_invoice, invoice_day = excluded.invoice_day,
                   target_month = excluded.target_month, due_days = excluded.due_days, send_on_create = excluded.send_on_create,
                   auto_remind = excluded.auto_remind, remind_after_days = excluded.remind_after_days,
                   remind_every_days = excluded.remind_every_days, updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(
            user.tenantId(),
            s.autoInvoice(),
            s.invoiceDay(),
            s.targetMonth(),
            s.dueDays(),
            s.sendOnCreate(),
            s.autoRemind(),
            s.remindAfterDays(),
            s.remindEveryDays(),
            user.userId())
        .update();
    return view();
  }

  private View view() {
    return jdbc.sql(
            """
            select auto_invoice, invoice_day, target_month, due_days, send_on_create, auto_remind, remind_after_days,
                   remind_every_days, last_invoice_run, last_remind_run from billing_automation
            """)
        .query(
            (rs, i) ->
                new View(
                    new Settings(
                        rs.getBoolean(1),
                        rs.getInt(2),
                        rs.getString(3),
                        rs.getInt(4),
                        rs.getBoolean(5),
                        rs.getBoolean(6),
                        rs.getInt(7),
                        rs.getInt(8)),
                    rs.getObject(9, LocalDate.class),
                    rs.getObject(10, LocalDate.class)))
        .optional()
        .orElse(new View(Settings.DEFAULT, null, null));
  }

  // =====================================================================
  // 배치
  // =====================================================================

  /** 자동 청구 대상 청구 월. 청구일이 이번 달 지정일이고, NEXT면 다음 달 청구서 */
  static Optional<YearMonth> invoiceMonth(Settings s, LocalDate today) {
    if (!s.autoInvoice() || today.getDayOfMonth() != s.invoiceDay()) {
      return Optional.empty();
    }
    YearMonth ym = YearMonth.from(today);
    return Optional.of("NEXT".equals(s.targetMonth()) ? ym.plusMonths(1) : ym);
  }

  /** 오늘 자동 청구를 아직 안 했으면 모든 학원에 대해 한다. 학원별 생성 건수를 돌려준다(이미 했으면 null) */
  Map<String, Object> runInvoices(LocalDate today) {
    return forEachTenant(
        INVOICE_JOB,
        today,
        (tenantId, actor) -> {
          Settings s = view().settings();
          Optional<YearMonth> month = invoiceMonth(s, today);
          if (month.isEmpty()) {
            return null;
          }
          InvoiceController.BatchResult r =
              invoices.runBatchFor(
                  actor, month.get(), today.plusDays(s.dueDays()), s.sendOnCreate(), null);
          jdbc.sql("update billing_automation set last_invoice_run = ? where tenant_id = ?")
              .params(today, tenantId)
              .update();
          return r.created() + r.skipped() == 0
              ? null
              : Map.of("created", r.created(), "sent", r.sent());
        });
  }

  /** 오늘 자동 미납 안내를 아직 안 했으면 모든 학원에 대해 한다 */
  Map<String, Object> runReminders(LocalDate today) {
    return forEachTenant(
        REMIND_JOB,
        today,
        (tenantId, actor) -> {
          Settings s = view().settings();
          if (!s.autoRemind()) {
            return null;
          }
          List<UUID> students =
              jdbc.sql(
                      """
                      select student_id from invoice where status in ('UNPAID', 'PARTIAL') and student_id is not null
                       group by student_id
                      having min(due_date) <= ?::date - ?
                         and (max(last_reminded_at) is null or max(last_reminded_at) < now() - make_interval(days => ?) + interval '1 hour')
                      """)
                  .params(today, s.remindAfterDays(), s.remindEveryDays())
                  .query(UUID.class)
                  .list();
          int sent = students.isEmpty() ? 0 : invoices.remindFor(actor, students);
          jdbc.sql("update billing_automation set last_remind_run = ? where tenant_id = ?")
              .params(today, tenantId)
              .update();
          return students.isEmpty() ? null : Map.of("targets", students.size(), "sent", sent);
        });
  }

  @FunctionalInterface
  interface TenantWork {
    /** 학원 트랜잭션 안에서 실행된다. 기록할 것이 없으면 null */
    Map<String, Object> run(UUID tenantId, CurrentUser actor);
  }

  private Map<String, Object> forEachTenant(String job, LocalDate today, TenantWork work) {
    String key = today.toString();
    if (!runs.claim(job, key)) {
      return null;
    }
    Map<String, Object> detail = new LinkedHashMap<>();
    int failed = 0;
    try {
      for (UUID tenantId : runs.activeTenants()) {
        Optional<CurrentUser> owner = runs.ownerOf(tenantId);
        if (owner.isEmpty()) {
          continue;
        }
        try {
          Map<String, Object> result =
              TenantContext.call(tenantId, () -> tx.execute(st -> work.run(tenantId, owner.get())));
          if (result != null) {
            detail.put(tenantId.toString(), result);
          }
        } catch (RuntimeException ex) {
          // 한 학원의 실패가 다른 학원을 막지 않는다
          failed++;
          log.error("{}: 학원 {} 처리 실패", job, tenantId, ex);
          detail.put(tenantId.toString(), Map.of("error", String.valueOf(ex.getMessage())));
        }
      }
      detail.put("failedTenants", failed);
      runs.finish(job, key, detail);
      return detail;
    } catch (RuntimeException ex) {
      runs.fail(job, key, ex);
      throw ex;
    }
  }

  @Component
  @ConditionalOnProperty(name = "sigma.jobs.enabled", havingValue = "true", matchIfMissing = true)
  static class Schedule {
    private final BillingAutomation automation;

    Schedule(BillingAutomation automation) {
      this.automation = automation;
    }

    /** 매시 5분. 정해진 시각이 지났고 밤이 아니면 오늘 몫을 한다(서버가 꺼져 있었어도 켜지는 대로) */
    @Scheduled(cron = "0 5 * * * *", zone = "Asia/Seoul")
    void run() {
      ZonedDateTime now = ZonedDateTime.now(KST);
      int hour = now.getHour();
      try {
        if (hour >= INVOICE_HOUR && hour <= LAST_HOUR) {
          automation.runInvoices(now.toLocalDate());
        }
        if (hour >= REMIND_HOUR && hour <= LAST_HOUR) {
          automation.runReminders(now.toLocalDate());
        }
      } catch (RuntimeException ignored) {
        // JobRuns.fail에서 기록했다. 다음 시각에 다시 시도한다
      }
    }
  }
}
