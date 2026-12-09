package com.sigma.billing.cashreceipt;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 회계 관리 > 수납 > 현금영수증. 현장에서 받은 현금·계좌이체 수납에 토스페이먼츠 현금영수증 API로 현금영수증을 발급·취소한다.
 *
 * <p>받는 사람 번호를 비우면 기본 보호자 휴대폰으로, 그것도 없으면 국세청 자진발급 번호(010-000-1234)로 발급한다. 번호는 암호화해 저장하고 화면에는 가려서 보여
 * 준다. 외부 호출은 DB 트랜잭션 밖에서 하고, 요청 전에 이력을 남겨 두어 응답을 못 받아도 흔적이 남는다.
 *
 * <p>권한: 조회 BILLING_READ, 발급·취소 PAYMENT_WRITE(현장 수납과 같음), 시크릿 키 설정 SETTINGS_WRITE.
 */
@RestController
@RequestMapping("/api/v1/academy/cash-receipts")
class CashReceiptController {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 국세청 자진발급 번호 (구매자 정보를 모를 때) */
  static final String SELF_ISSUE_NUMBER = "0100001234";

  private static final String ORDER_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  record Settings(
      boolean enabled,
      boolean keyConfigured,
      String keyLast4,
      Boolean testMode,
      Instant keyUpdatedAt,
      String defaultType,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record SaveSettings(
      @NotNull Boolean enabled,
      @Size(max = 200)
          @Pattern(
              regexp = "^$|^(test|live)_sk_.+$",
              message = "토스페이먼츠 API 개별 연동 시크릿 키(test_sk_… 또는 live_sk_…)를 입력하세요")
          String secretKey,
      @NotNull @Pattern(regexp = "소득공제|지출증빙") String defaultType) {}

  record TestResult(boolean ok, String message) {}

  record Receipt(
      UUID id,
      UUID paymentId,
      String orderId,
      String orderName,
      String type,
      String identity,
      long amount,
      long canceledAmount,
      boolean testMode,
      String status,
      String issueStatus,
      String issueNumber,
      String receiptUrl,
      String failureMessage,
      Instant requestedAt,
      Instant canceledAt,
      String studentName) {}

  record Candidate(
      UUID paymentId,
      Instant paidAt,
      String method,
      long amount,
      String studentName,
      String invoiceNo,
      String title,
      String guardianPhone,
      boolean manualIssued,
      Receipt receipt) {}

  record Issue(
      UUID paymentId,
      @Positive Long amount,
      @Size(max = 100) String orderName,
      @Pattern(regexp = "^$|소득공제|지출증빙") String type,
      @Size(max = 30) String identity) {}

  record Cancel(@Positive Long amount) {}

  record RefreshResult(int checked, int updated) {}

  private record Key(String secret, boolean test) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final PiiCipher cipher;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final TossCashReceipts toss;

  CashReceiptController(
      DataSource dataSource,
      PlatformTransactionManager transactionManager,
      PiiCipher cipher,
      AccessGuard guard,
      AuditLogger audit,
      TossCashReceipts toss) {
    this.jdbc = JdbcClient.create(dataSource);
    this.tx = new TransactionTemplate(transactionManager);
    this.cipher = cipher;
    this.guard = guard;
    this.audit = audit;
    this.toss = toss;
  }

  // =====================================================================
  // 설정 (토스페이먼츠 시크릿 키)
  // =====================================================================
  @GetMapping("/settings")
  Settings settings() {
    guard.read(Permission.BILLING_READ);
    return tx.execute(status -> settingsView());
  }

  @PutMapping("/settings")
  Settings saveSettings(@Valid @RequestBody SaveSettings r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    boolean newKey = r.secretKey() != null && !r.secretKey().isBlank();
    Settings saved =
        tx.execute(
            status -> {
              boolean stored =
                  jdbc.sql("select secret_key_enc is not null from tenant_cash_receipt_setting")
                      .query(Boolean.class)
                      .optional()
                      .orElse(false);
              if (r.enabled() && !newKey && !stored) {
                throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED, "사용하려면 토스페이먼츠 시크릿 키를 입력하세요.");
              }
              jdbc.sql(
                      """
                      insert into tenant_cash_receipt_setting (tenant_id, enabled, default_type, updated_by, updated_at)
                      values (?, ?, ?, ?, now())
                      on conflict (tenant_id) do update
                         set enabled = excluded.enabled, default_type = excluded.default_type,
                             updated_by = excluded.updated_by, updated_at = now()
                      """)
                  .params(user.tenantId(), r.enabled(), r.defaultType(), user.userId())
                  .update();
              if (newKey) {
                String key = r.secretKey().strip();
                jdbc.sql(
                        """
                        update tenant_cash_receipt_setting
                           set secret_key_enc = ?, secret_key_last4 = ?, secret_key_test = ?, secret_key_updated_at = now(),
                               last_tested_at = null, last_test_ok = null, last_test_message = null
                        """)
                    .params(
                        cipher.encrypt(key),
                        key.substring(Math.max(0, key.length() - 4)),
                        TossCashReceipts.isTestKey(key))
                    .update();
              }
              return settingsView();
            });
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_CASH_RECEIPT",
        null,
        Map.of("enabled", String.valueOf(r.enabled()), "keyChanged", String.valueOf(newKey)));
    return saved;
  }

  /** 연결 테스트: 저장된 키로 오늘 발급 내역을 조회해 본다 */
  @PostMapping("/settings/test")
  TestResult test() {
    guard.write(Permission.SETTINGS_WRITE);
    Optional<Key> key = tx.execute(status -> storedKey(false));
    TestResult result;
    if (key == null || key.isEmpty()) {
      result = new TestResult(false, "토스페이먼츠 시크릿 키를 먼저 저장하세요.");
    } else {
      try {
        toss.list(key.get().secret(), LocalDate.now(KST));
        result =
            new TestResult(
                true, "연결 성공 · " + (key.get().test() ? "테스트 키 (국세청에 실제 발급되지 않음)" : "운영 키"));
      } catch (BusinessException ex) {
        result = new TestResult(false, ex.getMessage());
      }
    }
    TestResult saved = result;
    tx.executeWithoutResult(
        status ->
            jdbc.sql(
                    "update tenant_cash_receipt_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ?")
                .params(saved.ok(), saved.message())
                .update());
    return result;
  }

  private Settings settingsView() {
    Map<String, Object> row =
        jdbc.sql("select * from tenant_cash_receipt_setting").query().listOfRows().stream()
            .findFirst()
            .orElse(Map.of());
    boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
    Boolean lastOk = (Boolean) row.get("last_test_ok");
    return new Settings(
        enabled,
        row.get("secret_key_enc") != null,
        (String) row.get("secret_key_last4"),
        (Boolean) row.get("secret_key_test"),
        instant(row.get("secret_key_updated_at")),
        row.get("default_type") == null ? "소득공제" : (String) row.get("default_type"),
        !enabled ? "OFF" : lastOk == null ? "NOT_TESTED" : lastOk ? "OK" : "ERROR",
        instant(row.get("last_tested_at")),
        (String) row.get("last_test_message"));
  }

  /** 사용 중인 시크릿 키. requireEnabled 면 꺼져 있을 때 안내와 함께 거절 */
  private Optional<Key> storedKey(boolean requireEnabled) {
    return jdbc.sql("select enabled, secret_key_enc from tenant_cash_receipt_setting")
        .query(
            (rs, i) -> {
              byte[] enc = rs.getBytes(2);
              if (enc == null || (requireEnabled && !rs.getBoolean(1))) {
                return null;
              }
              String secret = cipher.decrypt(enc);
              return new Key(secret, TossCashReceipts.isTestKey(secret));
            })
        .optional();
  }

  private Key requireKey() {
    return tx.execute(status -> storedKey(true))
        .orElseThrow(
            () ->
                new BusinessException(
                    ErrorCode.INVALID_STATE, "현금영수증 설정에서 토스페이먼츠 시크릿 키를 등록하고 사용으로 켜세요."));
  }

  // =====================================================================
  // 조회
  // =====================================================================
  /** 그 달 발급·취소 이력 */
  @GetMapping
  List<Receipt> list(@RequestParam(required = false) String month) {
    guard.read(Permission.BILLING_READ);
    YearMonth m = month(month);
    return tx.execute(
        status ->
            receipts(
                "where c.requested_at >= ?::date at time zone 'Asia/Seoul' and c.requested_at < (?::date + interval '1 month') at time zone 'Asia/Seoul' order by c.requested_at desc",
                m.atDay(1),
                m.atDay(1)));
  }

  /** 그 달 현장 수납(현금·계좌이체) — 현금영수증 발급 대상 */
  @GetMapping("/candidates")
  List<Candidate> candidates(@RequestParam(required = false) String month) {
    guard.read(Permission.BILLING_READ);
    YearMonth m = month(month);
    return tx.execute(
        status -> {
          Map<UUID, Receipt> latest = new java.util.HashMap<>();
          receipts(
                  """
                  where c.payment_id is not null
                    and c.status <> 'FAILED'
                  order by c.requested_at
                  """)
              .forEach(r -> latest.put(r.paymentId(), r));
          return jdbc.sql(
                  """
                  select p.id, coalesce(p.paid_at, p.created_at) as paid_at, p.method, p.amount - p.refunded_amount as amount,
                         p.cash_receipt, coalesce(s.name, '(삭제된 학생)') as student_name, i.invoice_no, i.title, g.phone_enc
                    from tuition_payment p
                    join invoice i on i.id = p.invoice_id
                    left join student s on s.id = i.student_id
                    left join lateral (select g.phone_enc from student_guardian sg join guardian g on g.id = sg.guardian_id
                                        where sg.student_id = i.student_id order by sg.is_primary desc limit 1) g on true
                   where p.method in ('CASH', 'TRANSFER')
                     and p.status in ('PAID', 'PARTIALLY_REFUNDED')
                     and coalesce(p.paid_at, p.created_at) >= ?::date at time zone 'Asia/Seoul'
                     and coalesce(p.paid_at, p.created_at) < (?::date + interval '1 month') at time zone 'Asia/Seoul'
                   order by coalesce(p.paid_at, p.created_at) desc
                  """)
              .params(m.atDay(1), m.atDay(1))
              .query(
                  (rs, i) -> {
                    UUID pid = rs.getObject("id", UUID.class);
                    byte[] phone = rs.getBytes("phone_enc");
                    return new Candidate(
                        pid,
                        rs.getTimestamp("paid_at").toInstant(),
                        rs.getString("method"),
                        rs.getLong("amount"),
                        rs.getString("student_name"),
                        rs.getString("invoice_no"),
                        rs.getString("title"),
                        phone == null ? null : Masking.phone(cipher.decrypt(phone)),
                        rs.getBoolean("cash_receipt"),
                        latest.get(pid));
                  })
              .list();
        });
  }

  private List<Receipt> receipts(String where, Object... params) {
    return jdbc.sql(
            """
            select c.*, coalesce(s.name, case when c.payment_id is null then null else '(삭제된 학생)' end) as student_name
              from cash_receipt c
              left join tuition_payment p on p.id = c.payment_id
              left join invoice i on i.id = p.invoice_id
              left join student s on s.id = i.student_id
            """
                + where)
        .params(params)
        .query(
            (rs, i) ->
                new Receipt(
                    rs.getObject("id", UUID.class),
                    rs.getObject("payment_id", UUID.class),
                    rs.getString("order_id"),
                    rs.getString("order_name"),
                    rs.getString("receipt_type"),
                    rs.getString("identity_masked"),
                    rs.getLong("amount"),
                    rs.getLong("canceled_amount"),
                    rs.getBoolean("test_mode"),
                    rs.getString("status"),
                    rs.getString("issue_status"),
                    rs.getString("issue_number"),
                    rs.getString("receipt_url"),
                    rs.getString("failure_message"),
                    rs.getTimestamp("requested_at").toInstant(),
                    instant(rs.getTimestamp("canceled_at")),
                    rs.getString("student_name")))
        .list();
  }

  private Receipt receipt(UUID id) {
    return tx.execute(status -> receipts("where c.id = ?", id)).stream()
        .findFirst()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "현금영수증을 찾을 수 없습니다."));
  }

  // =====================================================================
  // 발급·취소
  // =====================================================================
  /** 발급. paymentId 가 있으면 그 수납 건 금액·학생으로, 없으면 금액·이름을 받아 따로 발급 */
  @PostMapping
  Receipt issue(@Valid @RequestBody Issue r) {
    CurrentUser user = guard.write(Permission.PAYMENT_WRITE);
    Key key = requireKey();
    record Prepared(
        UUID id, String orderId, String orderName, long amount, String type, String identity) {}
    Prepared p =
        tx.execute(
            status -> {
              String type =
                  r.type() == null || r.type().isBlank()
                      ? jdbc.sql("select default_type from tenant_cash_receipt_setting")
                          .query(String.class)
                          .optional()
                          .orElse("소득공제")
                      : r.type();
              long amount;
              String orderName;
              String identity = digits(r.identity());
              if (r.paymentId() != null) {
                Map<String, Object> pay =
                    jdbc
                        .sql(
                            """
                            select p.method, p.status, p.amount - p.refunded_amount as amount, i.title, i.student_id
                              from tuition_payment p join invoice i on i.id = p.invoice_id
                             where p.id = ? for update of p
                            """)
                        .param(r.paymentId())
                        .query()
                        .listOfRows()
                        .stream()
                        .findFirst()
                        .orElseThrow(
                            () -> new BusinessException(ErrorCode.NOT_FOUND, "수납 내역을 찾을 수 없습니다."));
                if (!List.of("CASH", "TRANSFER").contains((String) pay.get("method"))) {
                  throw new BusinessException(
                      ErrorCode.INVALID_STATE, "현금·계좌이체 수납만 현금영수증을 발급합니다. 카드 결제는 카드 전표가 증빙입니다.");
                }
                if (!List.of("PAID", "PARTIALLY_REFUNDED").contains((String) pay.get("status"))) {
                  throw new BusinessException(ErrorCode.INVALID_STATE, "취소·환불된 수납에는 발급할 수 없습니다.");
                }
                boolean active =
                    jdbc.sql(
                            "select exists (select 1 from cash_receipt where payment_id = ? and status in ('REQUESTED','ISSUED','PARTIAL_CANCELED'))")
                        .param(r.paymentId())
                        .query(Boolean.class)
                        .single();
                if (active) {
                  throw new BusinessException(
                      ErrorCode.INVALID_STATE, "이미 현금영수증을 발급한 수납입니다. 다시 발급하려면 먼저 취소하세요.");
                }
                long left = ((Number) pay.get("amount")).longValue();
                amount = r.amount() == null ? left : r.amount();
                if (amount > left) {
                  throw new BusinessException(
                      ErrorCode.VALIDATION_FAILED, "수납 금액(" + left + "원)보다 많이 발급할 수 없습니다.");
                }
                orderName =
                    blank(r.orderName()) ? (String) pay.get("title") : r.orderName().strip();
                if (identity == null && "소득공제".equals(type)) {
                  identity = guardianPhone((UUID) pay.get("student_id"));
                }
              } else {
                if (r.amount() == null || blank(r.orderName())) {
                  throw new BusinessException(
                      ErrorCode.VALIDATION_FAILED, "수납 건 없이 발급할 때는 금액과 거래 내용을 입력하세요.");
                }
                amount = r.amount();
                orderName = r.orderName().strip();
              }
              if (identity == null) {
                if ("지출증빙".equals(type)) {
                  throw new BusinessException(
                      ErrorCode.VALIDATION_FAILED, "지출증빙용은 받는 사업자등록번호를 입력하세요.");
                }
                identity = SELF_ISSUE_NUMBER;
              }
              validateIdentity(type, identity);
              String orderId = newOrderId();
              UUID id =
                  jdbc.sql(
                          """
                          insert into cash_receipt (tenant_id, payment_id, order_id, order_name, receipt_type, identity_enc,
                                                    identity_masked, amount, test_mode, status, created_by)
                          values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'REQUESTED', ?) returning id
                          """)
                      .params(
                          user.tenantId(),
                          r.paymentId(),
                          orderId,
                          orderName,
                          type,
                          cipher.encrypt(identity),
                          maskIdentity(identity),
                          amount,
                          key.test(),
                          user.userId())
                      .query(UUID.class)
                      .single();
              return new Prepared(id, orderId, orderName, amount, type, identity);
            });
    try {
      JsonNode res =
          toss.issue(key.secret(), p.orderId(), p.orderName(), p.amount(), p.type(), p.identity());
      String issueStatus = res.path("issueStatus").asString("IN_PROGRESS");
      tx.executeWithoutResult(
          status -> {
            jdbc.sql(
                    """
                    update cash_receipt
                       set receipt_key = ?, issue_number = ?, receipt_url = ?, issue_status = ?, status = ?,
                           failure_code = ?, failure_message = ?, updated_at = now()
                     where id = ?
                    """)
                .params(
                    text(res, "receiptKey"),
                    text(res, "issueNumber"),
                    text(res, "receiptUrl"),
                    issueStatus,
                    statusOf(issueStatus),
                    text(res.path("failure"), "code"),
                    text(res.path("failure"), "message"),
                    p.id())
                .update();
            if (r.paymentId() != null && !"FAILED".equals(issueStatus)) {
              jdbc.sql(
                      "update tuition_payment set cash_receipt = true, updated_at = now() where id = ?")
                  .param(r.paymentId())
                  .update();
            }
          });
    } catch (BusinessException ex) {
      tx.executeWithoutResult(
          status ->
              jdbc.sql(
                      "update cash_receipt set status = 'FAILED', failure_message = ?, updated_at = now() where id = ?")
                  .params(ex.getMessage(), p.id())
                  .update());
      throw ex;
    }
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "CASH_RECEIPT_ISSUE",
        "CASH_RECEIPT",
        p.id(),
        Map.of(
            "amount",
            String.valueOf(p.amount()),
            "type",
            p.type(),
            "test",
            String.valueOf(key.test())));
    return receipt(p.id());
  }

  /** 취소. 금액을 비우면 남은 금액 전부 */
  @PostMapping("/{id}/cancel")
  Receipt cancel(@PathVariable UUID id, @Valid @RequestBody(required = false) Cancel r) {
    CurrentUser user = guard.write(Permission.PAYMENT_WRITE);
    Key key = requireKey();
    Receipt cur = receipt(id);
    if (!List.of("REQUESTED", "ISSUED", "PARTIAL_CANCELED").contains(cur.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "취소할 수 있는 현금영수증이 아닙니다.");
    }
    String receiptKey =
        tx.execute(
            status ->
                jdbc.sql("select receipt_key from cash_receipt where id = ?")
                    .param(id)
                    .query(String.class)
                    .optional()
                    .orElse(null));
    if (receiptKey == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "토스페이먼츠 발급 키가 없어 취소할 수 없습니다.");
    }
    long left = cur.amount() - cur.canceledAmount();
    Long amount = r == null ? null : r.amount();
    if (amount != null && amount > left) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "남은 금액(" + left + "원)보다 많이 취소할 수 없습니다.");
    }
    long canceled = amount == null ? left : amount;
    JsonNode res =
        toss.cancel(
            key.secret(),
            receiptKey,
            amount == null || amount == left ? null : amount,
            "cancel-" + id + "-" + (cur.canceledAmount() + canceled));
    boolean full = cur.canceledAmount() + canceled >= cur.amount();
    tx.executeWithoutResult(
        status -> {
          jdbc.sql(
                  """
                  update cash_receipt
                     set canceled_amount = canceled_amount + ?, cancel_receipt_key = ?, canceled_at = now(),
                         status = ?, updated_at = now()
                   where id = ?
                  """)
              .params(canceled, text(res, "receiptKey"), full ? "CANCELED" : "PARTIAL_CANCELED", id)
              .update();
          if (full && cur.paymentId() != null) {
            jdbc.sql(
                    "update tuition_payment set cash_receipt = false, updated_at = now() where id = ?")
                .param(cur.paymentId())
                .update();
          }
        });
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "CASH_RECEIPT_CANCEL",
        "CASH_RECEIPT",
        id,
        Map.of("amount", String.valueOf(canceled)));
    return receipt(id);
  }

  /** 발급 승인 결과 새로고침 (토스는 요청 1~2일 뒤 승인 여부를 확정한다) */
  @PostMapping("/refresh")
  RefreshResult refresh(@RequestParam(required = false) String month) {
    guard.write(Permission.PAYMENT_WRITE);
    Key key = requireKey();
    YearMonth m = month(month);
    record Pending(UUID id, String receiptKey, LocalDate date) {}
    List<Pending> pending =
        tx.execute(
            status ->
                jdbc.sql(
                        """
                        select id, receipt_key, (requested_at at time zone 'Asia/Seoul')::date
                          from cash_receipt
                         where receipt_key is not null and coalesce(issue_status, 'IN_PROGRESS') = 'IN_PROGRESS'
                           and status in ('REQUESTED', 'ISSUED', 'PARTIAL_CANCELED')
                           and requested_at >= ?::date at time zone 'Asia/Seoul'
                           and requested_at < (?::date + interval '1 month') at time zone 'Asia/Seoul'
                        """)
                    .params(m.atDay(1), m.atDay(1))
                    .query(
                        (rs, i) ->
                            new Pending(
                                rs.getObject(1, UUID.class),
                                rs.getString(2),
                                rs.getObject(3, LocalDate.class)))
                    .list());
    int updated = 0;
    Map<LocalDate, JsonNode> byDate = new java.util.HashMap<>();
    for (Pending p : pending) {
      JsonNode data =
          byDate.computeIfAbsent(p.date(), d -> toss.list(key.secret(), d).path("data"));
      for (JsonNode item : data) {
        if (!p.receiptKey().equals(item.path("receiptKey").asString(""))) {
          continue;
        }
        String issueStatus = item.path("issueStatus").asString("IN_PROGRESS");
        if ("IN_PROGRESS".equals(issueStatus)) {
          break;
        }
        tx.executeWithoutResult(
            status ->
                jdbc.sql(
                        """
                        update cash_receipt
                           set issue_status = ?, issue_number = coalesce(?, issue_number), receipt_url = coalesce(?, receipt_url),
                               status = case when ? = 'FAILED' then 'FAILED' when status = 'REQUESTED' then 'ISSUED' else status end,
                               failure_code = ?, failure_message = ?, updated_at = now()
                         where id = ?
                        """)
                    .params(
                        issueStatus,
                        text(item, "issueNumber"),
                        text(item, "receiptUrl"),
                        issueStatus,
                        text(item.path("failure"), "code"),
                        text(item.path("failure"), "message"),
                        p.id())
                    .update());
        updated++;
        break;
      }
    }
    return new RefreshResult(pending.size(), updated);
  }

  // =====================================================================
  private String guardianPhone(UUID studentId) {
    if (studentId == null) {
      return null;
    }
    return jdbc.sql(
            """
            select g.phone_enc from student_guardian sg join guardian g on g.id = sg.guardian_id
             where sg.student_id = ? and g.phone_enc is not null order by sg.is_primary desc limit 1
            """)
        .param(studentId)
        .query((rs, i) -> digits(cipher.decrypt(rs.getBytes(1))))
        .optional()
        .orElse(null);
  }

  static void validateIdentity(String type, String identity) {
    if ("지출증빙".equals(type)) {
      if (identity.length() != 10) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사업자등록번호 10자리를 입력하세요.");
      }
    } else if (!(identity.matches("01\\d{8,9}") || identity.matches("\\d{13,19}"))) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "휴대폰 번호(010…) 또는 현금영수증 카드 번호(13~19자리)를 입력하세요.");
    }
  }

  static String maskIdentity(String identity) {
    if (SELF_ISSUE_NUMBER.equals(identity)) {
      return "010-000-1234 (자진발급)";
    }
    if (identity.startsWith("01")) {
      return Masking.phone(identity);
    }
    if (identity.length() == 10) {
      return identity.substring(0, 3) + "-" + identity.substring(3, 5) + "-*****";
    }
    return identity.substring(0, 4) + "-****-****-" + identity.substring(identity.length() - 4);
  }

  static String statusOf(String issueStatus) {
    return switch (issueStatus) {
      case "COMPLETED" -> "ISSUED";
      case "FAILED" -> "FAILED";
      default -> "REQUESTED";
    };
  }

  /** 토스 orderId: 영문·숫자·-_= 6~64자 */
  static String newOrderId() {
    StringBuilder sb =
        new StringBuilder("SGCR-")
            .append(LocalDate.now(KST).format(DateTimeFormatter.BASIC_ISO_DATE))
            .append('-');
    for (int i = 0; i < 12; i++) {
      sb.append(ORDER_CHARS.charAt(RANDOM.nextInt(ORDER_CHARS.length())));
    }
    return sb.toString();
  }

  private static YearMonth month(String month) {
    return month == null || month.isBlank() ? YearMonth.now(KST) : YearMonth.parse(month);
  }

  private static String digits(String s) {
    if (s == null) {
      return null;
    }
    String d = s.replaceAll("[^0-9]", "");
    return d.isEmpty() ? null : d;
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  private static String text(JsonNode node, String field) {
    JsonNode v = node.path(field);
    return v.isMissingNode() || v.isNull() ? null : v.asString();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
