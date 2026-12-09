package com.sigma.subscription;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.jobs.JobRuns;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > 구독: 결제수단(빌링키) 등록·해지 예약·결제 상태 (FR-AC-103).
 *
 * <p>정지(SUSPENDED) 학원도 결제수단을 등록해 복구할 수 있어야 하므로 조회 권한 판정({@code guard.read})을 쓰고, 구독 관리 권한은 그대로
 * 검사한다.
 */
@RestController
class SubscriptionController {

  record BillingView(
      String gateway,
      boolean billingEnabled,
      String status,
      String cardDisplay,
      boolean cancelAtPeriodEnd,
      Instant currentPeriodEnd,
      Instant suspendAt,
      Outstanding outstanding) {}

  record Outstanding(
      UUID invoiceId, long amount, int failures, Instant nextRetryAt, String lastFailure) {}

  record PaymentMethod(@NotBlank(message = "빌링키가 없습니다") @Size(max = 200) String billingKey) {}

  record Cancel(@NotNull Boolean cancel) {}

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final SubscriptionBilling billing;
  private final boolean billingEnabled;

  SubscriptionController(
      PlatformDb db,
      PiiCipher cipher,
      AccessGuard guard,
      AuditLogger audit,
      SubscriptionBilling billing,
      @Value("${sigma.subscription.billing.enabled:false}") boolean billingEnabled) {
    this.db = db;
    this.cipher = cipher;
    this.guard = guard;
    this.audit = audit;
    this.billing = billing;
    this.billingEnabled = billingEnabled;
  }

  @GetMapping("/api/v1/academy/subscription/billing")
  BillingView view() {
    CurrentUser user = guard.read(Permission.SUBSCRIPTION_MANAGE);
    return view(user.requireTenant());
  }

  /** 결제사 SDK로 발급받은 빌링키 등록. 밀린 결제가 있으면 바로 결제해 정지·결제 확인 필요 상태를 푼다 */
  @PutMapping("/api/v1/academy/subscription/payment-method")
  BillingView paymentMethod(@Valid @RequestBody PaymentMethod r) {
    CurrentUser user = guard.read(Permission.SUBSCRIPTION_MANAGE);
    UUID tenantId = user.requireTenant();
    BillingGateway gateway =
        billing
            .gateway()
            .orElseThrow(
                () ->
                    new BusinessException(
                        ErrorCode.INVALID_STATE, "결제사 연동 전이라 결제수단을 등록할 수 없습니다. 고객센터로 문의하세요."));
    String key = r.billingKey().strip();
    String card =
        gateway
            .lookup(key)
            .orElseThrow(
                () -> new BusinessException(ErrorCode.VALIDATION_FAILED, "결제사에서 확인되지 않는 결제수단입니다."));
    int updated =
        db.jdbc()
            .sql(
                """
                update subscription set billing_key_enc = ?, card_display = ?, pg_provider = ?, updated_at = now()
                 where tenant_id = ? and status <> 'CANCELED'
                """)
            .params(cipher.encrypt(key), card, gateway.name(), tenantId)
            .update();
    if (updated == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "구독 정보가 없습니다.");
    }
    audit.record(
        ActorType.USER,
        user.userId(),
        tenantId,
        "PAYMENT_METHOD_CHANGE",
        "TENANT",
        tenantId,
        Map.of("card", card));
    String status = status(tenantId);
    if (billingEnabled && ("PAST_DUE".equals(status) || "SUSPENDED".equals(status))) {
      billing.settleOutstanding(tenantId, Instant.now());
    }
    return view(tenantId);
  }

  /** 해지 예약(이번 기간이 끝나면 해지) 또는 예약 취소 */
  @PostMapping("/api/v1/academy/subscription/cancel")
  BillingView cancel(@Valid @RequestBody Cancel r) {
    CurrentUser user = guard.write(Permission.SUBSCRIPTION_MANAGE);
    UUID tenantId = user.requireTenant();
    int updated =
        db.jdbc()
            .sql(
                """
                update subscription set cancel_at_period_end = ?, updated_at = now()
                 where tenant_id = ? and status in ('TRIAL', 'ACTIVE', 'PAST_DUE')
                """)
            .params(r.cancel(), tenantId)
            .update();
    if (updated == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "해지를 예약할 수 있는 구독이 없습니다.");
    }
    audit.record(
        ActorType.USER,
        user.userId(),
        tenantId,
        r.cancel() ? "SUBSCRIPTION_CANCEL_SCHEDULED" : "SUBSCRIPTION_CANCEL_WITHDRAWN",
        "TENANT",
        tenantId,
        null);
    return view(tenantId);
  }

  private String status(UUID tenantId) {
    return db.jdbc()
        .sql("select status from subscription where tenant_id = ? and status <> 'CANCELED'")
        .param(tenantId)
        .query(String.class)
        .optional()
        .orElse("CANCELED");
  }

  private BillingView view(UUID tenantId) {
    Map<String, Object> s =
        db
            .jdbc()
            .sql(
                """
                select status, card_display, cancel_at_period_end, current_period_end, suspend_at
                  from subscription where tenant_id = ? and status <> 'CANCELED'
                """)
            .param(tenantId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "구독 정보가 없습니다."));
    Outstanding outstanding =
        db.jdbc()
            .sql(
                """
                select i.id, i.total_amount, i.retry_count, i.next_retry_at,
                       (select p.failure_message from subscription_payment p where p.invoice_id = i.id
                         order by p.attempt_no desc limit 1) as last_failure
                  from subscription_invoice i where i.tenant_id = ? and i.status in ('FAILED', 'PENDING')
                 order by i.period_start limit 1
                """)
            .param(tenantId)
            .query(
                (rs, i) ->
                    new Outstanding(
                        rs.getObject("id", UUID.class),
                        rs.getLong("total_amount"),
                        rs.getInt("retry_count"),
                        instant(rs.getTimestamp("next_retry_at")),
                        rs.getString("last_failure")))
            .optional()
            .orElse(null);
    return new BillingView(
        billing.gateway().map(BillingGateway::name).orElse(null),
        billingEnabled,
        (String) s.get("status"),
        (String) s.get("card_display"),
        Boolean.TRUE.equals(s.get("cancel_at_period_end")),
        instant((Timestamp) s.get("current_period_end")),
        instant((Timestamp) s.get("suspend_at")),
        outstanding);
  }

  private static Instant instant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }

  /** 매시 10분: 갱신·체험 종료·재시도·정지. 결제사 연동 전에는 꺼 둔다 ({@code sigma.subscription.billing.enabled}) */
  @Component
  @ConditionalOnExpression(
      "${sigma.subscription.billing.enabled:false} and ${sigma.jobs.enabled:true}")
  static class Schedule {
    static final String JOB = "subscription.billing";
    private final SubscriptionBilling billing;
    private final JobRuns runs;

    Schedule(SubscriptionBilling billing, JobRuns runs) {
      this.billing = billing;
      this.runs = runs;
    }

    @Scheduled(cron = "0 10 * * * *", zone = "Asia/Seoul")
    void run() {
      String key =
          ZonedDateTime.now(SubscriptionBilling.KST)
              .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH"));
      if (!runs.claim(JOB, key)) {
        return;
      }
      try {
        runs.finish(JOB, key, billing.runDue(Instant.now()));
      } catch (RuntimeException ex) {
        runs.fail(JOB, key, ex);
      }
    }
  }
}
