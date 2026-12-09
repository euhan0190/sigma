package com.sigma.subscription;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.security.AccessGuard;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 구독 정기결제 상태 흐름 (FR-PA-013, 014, 데이터 모델 4.4).
 *
 * <pre>
 * TRIAL ──체험 종료·결제 성공──▶ ACTIVE ──갱신일 결제 실패──▶ PAST_DUE ──재시도 성공──▶ ACTIVE
 *   │                              │                         │
 *   └─체험 종료·결제수단 없음──▶ SUSPENDED ◀──최종 실패 + 7일──┘
 *                                  ▲ 결제수단 등록·결제 성공 시 ACTIVE로 복구
 * ACTIVE ──해지 예약 + 기간 만료──▶ CANCELED
 * </pre>
 *
 * <ul>
 *   <li>갱신일에 다음 기간 청구서를 만들고 결제한다. 실패하면 1·3·7일 차에 재시도하고, 마지막 재시도도 실패하면 7일 뒤 정지한다
 *   <li>체험이 끝났는데 결제수단이 없으면 정지(조회만 가능)한다. 설계는 해지(CANCELED)였으나, 해지하면 로그인·데이터 내보내기를 할 수 없어 결제수단을 등록하면
 *       바로 복구되는 정지로 둔다
 *   <li>요금제 가격은 공급가이고 부가세 10%를 더해 결제한다
 *   <li>{@code tenant.status}는 {@code subscription.status}와 같은 트랜잭션에서 맞춘다
 * </ul>
 */
@Service
public class SubscriptionBilling {

  private static final Logger log = LoggerFactory.getLogger(SubscriptionBilling.class);
  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 첫 실패(갱신일) 기준 재시도 일차 */
  static final int[] RETRY_DAYS = {1, 3, 7};

  static final Duration SUSPEND_AFTER_FINAL = Duration.ofDays(7);
  static final int VAT_PERCENT = 10;

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final Optional<BillingGateway> gateway;

  SubscriptionBilling(
      PlatformDb db,
      PiiCipher cipher,
      AccessGuard guard,
      AuditLogger audit,
      Optional<BillingGateway> gateway) {
    this.db = db;
    this.cipher = cipher;
    this.guard = guard;
    this.audit = audit;
    this.gateway = gateway;
  }

  Optional<BillingGateway> gateway() {
    return gateway;
  }

  record Sub(
      UUID id,
      UUID tenantId,
      String status,
      UUID planId,
      UUID nextPlanId,
      long price,
      String cycle,
      Instant periodEnd,
      boolean cancelAtPeriodEnd,
      byte[] billingKeyEnc) {}

  // =====================================================================
  // 배치: 갱신·체험 종료 → 재시도 → 정지
  // =====================================================================
  Map<String, Object> runDue(Instant now) {
    Map<String, Object> detail = new LinkedHashMap<>();
    int renewed = 0;
    int failed = 0;
    int canceled = 0;
    int suspended = 0;
    for (Sub s : dueSubscriptions(now)) {
      try {
        switch (settlePeriodEnd(s, now)) {
          case PAID -> renewed++;
          case FAILED -> failed++;
          case CANCELED -> canceled++;
          case SUSPENDED -> suspended++;
          case SKIPPED -> {}
        }
      } catch (RuntimeException ex) {
        failed++;
        log.error("구독 갱신 실패: subscription={}", s.id(), ex);
      }
    }
    int retried = 0;
    for (UUID invoiceId : retryDue(now)) {
      try {
        retried += attempt(invoiceId, now) == Outcome.PAID ? 1 : 0;
      } catch (RuntimeException ex) {
        log.error("구독 재결제 실패: invoice={}", invoiceId, ex);
      }
    }
    suspended += suspendOverdue(now);
    detail.put("renewed", renewed);
    detail.put("failed", failed);
    detail.put("retriedPaid", retried);
    detail.put("canceled", canceled);
    detail.put("suspended", suspended);
    return detail;
  }

  enum Outcome {
    PAID,
    FAILED,
    CANCELED,
    SUSPENDED,
    SKIPPED
  }

  private List<Sub> dueSubscriptions(Instant now) {
    return db.jdbc()
        .sql(
            """
            select id, tenant_id, status, plan_id, next_plan_id, price, billing_cycle, current_period_end,
                   cancel_at_period_end, billing_key_enc
              from subscription where status in ('TRIAL', 'ACTIVE') and current_period_end <= ?
             order by current_period_end
            """)
        .param(Timestamp.from(now))
        .query(SubscriptionBilling::sub)
        .list();
  }

  private static Sub sub(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
    return new Sub(
        rs.getObject("id", UUID.class),
        rs.getObject("tenant_id", UUID.class),
        rs.getString("status"),
        rs.getObject("plan_id", UUID.class),
        rs.getObject("next_plan_id", UUID.class),
        rs.getLong("price"),
        rs.getString("billing_cycle"),
        rs.getTimestamp("current_period_end").toInstant(),
        rs.getBoolean("cancel_at_period_end"),
        rs.getBytes("billing_key_enc"));
  }

  /** 기간이 끝난 구독: 해지 예약이면 해지, 아니면 다음 기간 청구서를 만들어 결제한다 */
  Outcome settlePeriodEnd(Sub s, Instant now) {
    if (s.cancelAtPeriodEnd()) {
      db.transaction()
          .executeWithoutResult(
              st -> {
                db.jdbc()
                    .sql(
                        "update subscription set status = 'CANCELED', canceled_at = now(), updated_at = now() where id = ?")
                    .param(s.id())
                    .update();
                setTenantStatus(s.tenantId(), "CANCELED");
                // 데이터는 30일 뒤 파기 예정 (FR-AC-105). 파기 배치는 전체 데이터 내보내기를 만든 뒤 켠다
                db.jdbc()
                    .sql(
                        "update tenant set canceled_at = now(), data_purge_at = now() + interval '30 days' where id = ?")
                    .param(s.tenantId())
                    .update();
              });
      audit.record(
          ActorType.SYSTEM,
          null,
          s.tenantId(),
          "SUBSCRIPTION_CANCELED",
          "SUBSCRIPTION",
          s.id(),
          null);
      evict(s.tenantId());
      return Outcome.CANCELED;
    }
    if (s.billingKeyEnc() == null && "TRIAL".equals(s.status())) {
      transition(s.id(), s.tenantId(), "SUSPENDED", null, "TRIAL_ENDED_NO_PAYMENT_METHOD");
      return Outcome.SUSPENDED;
    }
    UUID invoiceId = createInvoice(s, s.periodEnd());
    return attempt(invoiceId, now);
  }

  /** 다음 기간 청구서 (다운그레이드 예약이 있으면 새 요금제 가격). 이미 있으면 그 청구서 */
  UUID createInvoice(Sub s, Instant periodStart) {
    return db.transaction()
        .execute(
            st -> {
              UUID planId = s.planId();
              long price = s.price();
              if (s.nextPlanId() != null) {
                planId = s.nextPlanId();
                price =
                    db.jdbc()
                        .sql(
                            "select case when ? = 'YEARLY' then yearly_price else monthly_price end from plan where id = ?")
                        .params(s.cycle(), planId)
                        .query(Long.class)
                        .single();
                db.jdbc()
                    .sql(
                        "update subscription set plan_id = ?, price = ?, next_plan_id = null, updated_at = now() where id = ?")
                    .params(planId, price, s.id())
                    .update();
              }
              Instant end =
                  ZonedDateTime.ofInstant(periodStart, KST)
                      .plusMonths("YEARLY".equals(s.cycle()) ? 12 : 1)
                      .toInstant();
              long vat = Math.round(price * VAT_PERCENT / 100.0);
              db.jdbc()
                  .sql(
                      """
                      insert into subscription_invoice (tenant_id, subscription_id, period_start, period_end, supply_amount,
                                                        vat_amount, total_amount, status, due_at)
                      values (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                      on conflict (subscription_id, period_start) do nothing
                      """)
                  .params(
                      s.tenantId(),
                      s.id(),
                      Timestamp.from(periodStart),
                      Timestamp.from(end),
                      price,
                      vat,
                      price + vat,
                      Timestamp.from(periodStart))
                  .update();
              return db.jdbc()
                  .sql(
                      "select id from subscription_invoice where subscription_id = ? and period_start = ?")
                  .params(s.id(), Timestamp.from(periodStart))
                  .query(UUID.class)
                  .single();
            });
  }

  /** 청구서를 결제해 본다. 결제사 호출은 구독 잠금 안에서 해 같은 청구서를 동시에 두 번 결제하지 않는다 */
  Outcome attempt(UUID invoiceId, Instant now) {
    return db.transaction()
        .execute(
            st -> {
              Map<String, Object> inv =
                  db.jdbc()
                      .sql(
                          """
                          select i.id, i.tenant_id, i.subscription_id, i.status, i.total_amount, i.retry_count, i.due_at,
                                 i.period_start, i.period_end, s.billing_key_enc, p.name as plan_name
                            from subscription_invoice i join subscription s on s.id = i.subscription_id join plan p on p.id = s.plan_id
                           where i.id = ?
                          """)
                      .param(invoiceId)
                      .query()
                      .singleRow();
              UUID subId = (UUID) inv.get("subscription_id");
              UUID tenantId = (UUID) inv.get("tenant_id");
              db.jdbc()
                  .sql("select pg_advisory_xact_lock(hashtext(?))")
                  .param("subscription:" + subId)
                  .query()
                  .listOfRows();
              String status =
                  db.jdbc()
                      .sql("select status from subscription_invoice where id = ?")
                      .param(invoiceId)
                      .query(String.class)
                      .single();
              if ("PAID".equals(status) || "VOID".equals(status)) {
                return Outcome.SKIPPED;
              }
              long amount = ((Number) inv.get("total_amount")).longValue();
              int attemptNo =
                  db.jdbc()
                          .sql("select count(*) from subscription_payment where invoice_id = ?")
                          .param(invoiceId)
                          .query(Integer.class)
                          .single()
                      + 1;
              String paymentId = "sub-" + invoiceId + "-" + attemptNo;
              byte[] keyEnc = (byte[]) inv.get("billing_key_enc");
              BillingGateway.ChargeResult result;
              String provider;
              if (gateway.isEmpty()) {
                result = BillingGateway.ChargeResult.failed("NO_GATEWAY", "결제사가 연동되지 않았습니다");
                provider = "none";
              } else if (keyEnc == null) {
                result = BillingGateway.ChargeResult.failed("NO_PAYMENT_METHOD", "등록된 결제수단이 없습니다");
                provider = gateway.get().name();
              } else {
                provider = gateway.get().name();
                result =
                    gateway
                        .get()
                        .charge(
                            cipher.decrypt(keyEnc),
                            paymentId,
                            amount,
                            "Sigma " + inv.get("plan_name") + " 구독료");
              }
              db.jdbc()
                  .sql(
                      """
                      insert into subscription_payment (tenant_id, invoice_id, attempt_no, amount, status, pg_provider, pg_tx_id,
                                                        failure_code, failure_message, idempotency_key)
                      values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                      """)
                  .params(
                      tenantId,
                      invoiceId,
                      attemptNo,
                      amount,
                      result.success() ? "SUCCEEDED" : "FAILED",
                      provider,
                      result.txId(),
                      result.failureCode(),
                      result.failureMessage(),
                      paymentId)
                  .update();
              if (result.success()) {
                db.jdbc()
                    .sql(
                        "update subscription_invoice set status = 'PAID', paid_at = now(), next_retry_at = null, updated_at = now() where id = ?")
                    .param(invoiceId)
                    .update();
                db.jdbc()
                    .sql(
                        """
                        update subscription set status = 'ACTIVE', current_period_start = ?, current_period_end = ?, suspend_at = null,
                               updated_at = now() where id = ?
                        """)
                    .params(inv.get("period_start"), inv.get("period_end"), subId)
                    .update();
                setTenantStatus(tenantId, "ACTIVE");
                audit.record(
                    ActorType.SYSTEM,
                    null,
                    tenantId,
                    "SUBSCRIPTION_PAYMENT",
                    "SUBSCRIPTION_INVOICE",
                    invoiceId,
                    Map.of("amount", amount, "attempt", attemptNo));
                afterCommitEvict(tenantId);
                return Outcome.PAID;
              }
              // 실패: 첫 실패(갱신일) 기준 1·3·7일 차에 재시도, 마지막도 실패하면 7일 뒤 정지
              int failures = ((Number) inv.get("retry_count")).intValue() + 1;
              Instant due = ((Timestamp) inv.get("due_at")).toInstant();
              Instant nextRetry =
                  failures <= RETRY_DAYS.length
                      ? due.plus(Duration.ofDays(RETRY_DAYS[failures - 1]))
                      : null;
              db.jdbc()
                  .sql(
                      "update subscription_invoice set status = 'FAILED', retry_count = ?, next_retry_at = ?, updated_at = now() where id = ?")
                  .params(failures, nextRetry == null ? null : Timestamp.from(nextRetry), invoiceId)
                  .update();
              String subStatus =
                  db.jdbc()
                      .sql("select status from subscription where id = ?")
                      .param(subId)
                      .query(String.class)
                      .single();
              if (!"SUSPENDED".equals(subStatus)) {
                db.jdbc()
                    .sql(
                        "update subscription set status = 'PAST_DUE', suspend_at = ?, updated_at = now() where id = ?")
                    .params(
                        nextRetry == null ? Timestamp.from(now.plus(SUSPEND_AFTER_FINAL)) : null,
                        subId)
                    .update();
                setTenantStatus(tenantId, "PAST_DUE");
              }
              audit.record(
                  ActorType.SYSTEM,
                  null,
                  tenantId,
                  "SUBSCRIPTION_PAYMENT_FAILED",
                  "SUBSCRIPTION_INVOICE",
                  invoiceId,
                  Map.of(
                      "attempt",
                      attemptNo,
                      "code",
                      String.valueOf(result.failureCode()),
                      "final",
                      nextRetry == null));
              afterCommitEvict(tenantId);
              return Outcome.FAILED;
            });
  }

  private List<UUID> retryDue(Instant now) {
    return db.jdbc()
        .sql(
            "select id from subscription_invoice where status = 'FAILED' and next_retry_at <= ? order by next_retry_at")
        .param(Timestamp.from(now))
        .query(UUID.class)
        .list();
  }

  private int suspendOverdue(Instant now) {
    List<Map<String, Object>> rows =
        db.jdbc()
            .sql(
                "select id, tenant_id from subscription where status = 'PAST_DUE' and suspend_at <= ?")
            .param(Timestamp.from(now))
            .query()
            .listOfRows();
    for (Map<String, Object> r : rows) {
      transition((UUID) r.get("id"), (UUID) r.get("tenant_id"), "SUSPENDED", null, "FINAL_FAILURE");
    }
    return rows.size();
  }

  // =====================================================================
  // 결제수단 등록 후: 밀린 청구서를 바로 결제해 복구한다
  // =====================================================================
  /** 결제수단을 바꾼 학원의 밀린 결제를 처리한다. 실패한 청구서가 있으면 다시 결제하고, 체험 종료로 정지된 학원은 지금부터 새 기간 청구서를 만들어 결제한다. */
  Outcome settleOutstanding(UUID tenantId, Instant now) {
    Optional<UUID> failedInvoice =
        db.jdbc()
            .sql(
                "select id from subscription_invoice where tenant_id = ? and status in ('FAILED', 'PENDING') order by period_start limit 1")
            .param(tenantId)
            .query(UUID.class)
            .optional();
    if (failedInvoice.isPresent()) {
      return attempt(failedInvoice.get(), now);
    }
    Optional<Sub> suspended =
        db.jdbc()
            .sql(
                """
                select id, tenant_id, status, plan_id, next_plan_id, price, billing_cycle, current_period_end,
                       cancel_at_period_end, billing_key_enc
                  from subscription where tenant_id = ? and status = 'SUSPENDED'
                """)
            .param(tenantId)
            .query(SubscriptionBilling::sub)
            .optional();
    if (suspended.isPresent()) {
      return attempt(createInvoice(suspended.get(), now), now);
    }
    return Outcome.SKIPPED;
  }

  // =====================================================================
  private void transition(
      UUID subId, UUID tenantId, String status, Instant suspendAt, String reason) {
    db.transaction()
        .executeWithoutResult(
            st -> {
              db.jdbc()
                  .sql(
                      "update subscription set status = ?, suspend_at = ?, updated_at = now() where id = ?")
                  .params(status, suspendAt == null ? null : Timestamp.from(suspendAt), subId)
                  .update();
              setTenantStatus(tenantId, status);
            });
    audit.record(
        ActorType.SYSTEM,
        null,
        tenantId,
        "SUBSCRIPTION_" + status,
        "SUBSCRIPTION",
        subId,
        Map.of("reason", reason));
    evict(tenantId);
  }

  private void setTenantStatus(UUID tenantId, String status) {
    db.jdbc()
        .sql("update tenant set status = ?, updated_at = now() where id = ?")
        .params(status, tenantId)
        .update();
  }

  /** 권한 판정 캐시(60초)를 비워 상태 변경(정지·복구)이 바로 반영되게 한다 */
  private void evict(UUID tenantId) {
    db.jdbc()
        .sql("select id from tenant_member where tenant_id = ?")
        .param(tenantId)
        .query(UUID.class)
        .list()
        .forEach(guard::evict);
  }

  private void afterCommitEvict(UUID tenantId) {
    if (org.springframework.transaction.support.TransactionSynchronizationManager
        .isSynchronizationActive()) {
      org.springframework.transaction.support.TransactionSynchronizationManager
          .registerSynchronization(
              new org.springframework.transaction.support.TransactionSynchronization() {
                @Override
                public void afterCommit() {
                  evict(tenantId);
                }
              });
    } else {
      evict(tenantId);
    }
  }
}
