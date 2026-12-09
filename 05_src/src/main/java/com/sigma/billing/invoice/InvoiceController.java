package com.sigma.billing.invoice;

import com.sigma.messaging.AutoMessages;
import com.sigma.messaging.MessagePricing;
import com.sigma.messaging.TemplateText;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 청구·수납 (FR-AC-061~064): 청구서 목록, 월 일괄 청구, 청구서 발송·미납 독촉(문자), 현장 수납, 청구서 취소, 수납 내역.
 *
 * <p>월 일괄 청구 금액은 청구 월에 유효한 학생 수강료(student_tuition, 개별 할인 포함)에 켜져 있는 자동 할인 정책을 더해 만든다. 자동 할인은 항목 금액을
 * 넘지 않는다.
 *
 * <ul>
 *   <li>MULTI_CLASS: 반 항목이 2개 이상이면 두 번째 반 항목
 *   <li>LONG_TERM: 등록일이 청구 월 1일보다 1년 이상 앞이면 첫 항목 (정률은 청구 합계 기준, 1,000원 단위 반올림)
 *   <li>SIBLING: 같은 보호자에 연결된 다른 재원생이 있으면 첫 항목
 * </ul>
 *
 * 같은 학생·같은 월의 일괄 청구서는 한 번만 만든다(ux_invoice_monthly_batch).
 */
@RestController
@RequestMapping("/api/v1/academy")
class InvoiceController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String NO_PAY_LINK = "수납 알림 문구에 #{결제링크}가 없어 결제선생 결제 링크를 보낼 수 없습니다";
  private static final String PAID_AT_PAYSSAM =
      "결제선생에서 이미 결제된 청구서입니다. 청구서의 [결제 상태 확인]으로 수납을 반영하세요.";

  record Item(
      UUID studentTuitionId, UUID classGroupId, String description, long amount, long discount) {}

  record InvoiceRow(
      UUID id,
      String invoiceNo,
      UUID studentId,
      String billingMonth,
      String title,
      long gross,
      long discount,
      long total,
      long paid,
      String status,
      LocalDate dueDate,
      Instant issuedAt,
      Instant sentAt,
      Instant lastRemindedAt,
      List<Item> items,
      String studentName,
      String grade,
      String guardianPhone,
      int overdueDays,
      String payssamState,
      String payssamUrl,
      Instant payssamSentAt) {}

  record BatchPreviewRow(
      UUID studentId,
      String name,
      String grade,
      String items,
      long gross,
      long discount,
      long total,
      String result) {}

  record RunBatch(
      @NotNull @Pattern(regexp = "^\\d{4}-\\d{2}$", message = "청구월은 YYYY-MM 형식입니다") String month,
      @NotNull LocalDate dueDate,
      boolean sendNow,
      List<UUID> studentIds) {}

  record BatchResult(int created, int skipped, long total, int sent) {}

  /**
   * 월별 수납 한 행. tuition = 받아야 할 수강료(청구서가 있으면 청구 금액, 수납 조정 전), paid = 받은 금액.
   *
   * <p>state: NO_TUITION(수강료 없음) · NOT_ISSUED(청구 전) · UNPAID · PARTIAL · PAID
   */
  record CollectRow(
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String items,
      long tuition,
      long paid,
      long adjusted,
      String state,
      UUID invoiceId,
      Instant paidAt,
      boolean cashReceipt,
      long cashReceiptAmount) {}

  /** 납부완료 처리: amount(납부금액)를 받고, 수강료보다 적으면 차액을 '수납 조정'으로 감액해 완납으로 닫는다 */
  record Collect(
      @NotNull @Pattern(regexp = "^\\d{4}-\\d{2}$", message = "조회 월은 YYYY-MM 형식입니다") String month,
      @NotNull UUID studentId,
      @jakarta.validation.constraints.PositiveOrZero(message = "납부금액은 0원 이상입니다") long amount,
      @Pattern(regexp = "^$|CARD|EASY_PAY|VIRTUAL_ACCOUNT|TRANSFER|CASH") String method,
      String paidAt,
      Boolean cashReceipt) {}

  /** 납부완료된 달의 현금영수증 발행 여부를 나중에 체크·해제 */
  record CashReceipt(@NotNull UUID invoiceId, boolean issued) {}

  /** 납부완료 취소 (잘못 입력했을 때): 현장 수납과 수납 조정을 되돌려 미납으로 */
  record CollectCancel(@NotNull UUID invoiceId) {}

  record Ids(@NotEmpty List<UUID> ids) {}

  record StudentIds(@NotEmpty List<UUID> studentIds) {}

  record Payment(
      @NotNull @Pattern(regexp = "CARD|EASY_PAY|VIRTUAL_ACCOUNT|TRANSFER|CASH") String method,
      @Positive(message = "수납 금액을 입력하세요") long amount,
      String paidAt,
      String payerName) {}

  record OverdueRow(
      UUID studentId,
      String name,
      String grade,
      String guardianName,
      String guardianPhone,
      int invoices,
      long amount,
      int days,
      Instant lastRemindedAt,
      String classes) {}

  record PaymentRow(
      UUID id,
      UUID invoiceId,
      UUID studentId,
      String method,
      String channel,
      long amount,
      Instant paidAt,
      String status,
      String studentName,
      String invoiceNo,
      String title,
      boolean cashReceipt) {}

  /** 계산된 청구서 (저장 전) */
  record Draft(List<Item> items, long gross, long discount, long total, List<String> applied) {}

  /** 발송 전 확인: 받는 사람별로 실제 나갈 문구와 보내지 못하는 사유 */
  record PreviewItem(
      UUID refId,
      String studentName,
      String guardianName,
      String phone,
      String content,
      boolean sendable,
      String reason) {}

  record Preview(
      String kind,
      String channel,
      String templateCode,
      String template,
      List<PreviewItem> items,
      int sendable,
      long pointBalance,
      long pointsRequired) {}

  /** 보낼 메시지 한 건 (받는 사람·변수·사유) */
  private record Outgoing(
      UUID refId,
      UUID studentId,
      String studentName,
      UUID guardianId,
      String guardianName,
      String phone,
      String phoneHash,
      Map<String, String> values,
      String reason) {

    Outgoing with(Map<String, String> newValues, String newReason) {
      return new Outgoing(
          refId,
          studentId,
          studentName,
          guardianId,
          guardianName,
          phone,
          phoneHash,
          newValues,
          newReason);
    }
  }

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final AutoMessages messages;
  private final BillingMessages billingMessages;
  private final String portalLink;
  private final PaySsam paySsam;
  private final MessagePricing pricing;

  InvoiceController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      AutoMessages messages,
      BillingMessages billingMessages,
      PaySsam paySsam,
      MessagePricing pricing,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.messages = messages;
    this.billingMessages = billingMessages;
    this.portalLink = publicBaseUrl.replaceAll("/+$", "") + "/app/#/portal/invoices";
    this.paySsam = paySsam;
    this.pricing = pricing;
  }

  // =====================================================================
  // 청구서
  // =====================================================================
  @GetMapping("/invoices")
  @Transactional(readOnly = true)
  List<InvoiceRow> invoices(
      @RequestParam(required = false) String month,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String q) {
    guard.read(Permission.BILLING_READ);
    LocalDate monthStart =
        month == null || month.isBlank() ? null : YearMonth.parse(month).atDay(1);
    List<InvoiceRow> rows =
        query(
            """
        where (?::date is null or i.billing_month = ? or (i.billing_month is null and date_trunc('month', i.issued_at at time zone 'Asia/Seoul')::date = ?))
          and (? = '' or i.status = ?)
          and (? = '' or s.name like '%' || ? || '%' or i.invoice_no like '%' || ? || '%')
        order by i.invoice_no desc
        """,
            monthStart, monthStart, monthStart, nz(status), nz(status), nz(q), nz(q), nz(q));
    return rows;
  }

  /** 청구서가 있는 월 (최근 순, 이번 달 포함) */
  @GetMapping("/invoices/months")
  @Transactional(readOnly = true)
  List<String> months() {
    guard.read(Permission.BILLING_READ);
    List<String> months =
        new ArrayList<>(
            jdbc.sql(
                    """
                    select distinct to_char(coalesce(billing_month, date_trunc('month', issued_at at time zone 'Asia/Seoul')::date), 'YYYY-MM') as m
                      from invoice order by 1 desc
                    """)
                .query(String.class)
                .list());
    String current = YearMonth.now(KST).toString();
    if (!months.contains(current)) {
      months.add(0, current);
    }
    return months;
  }

  @PostMapping("/invoices/{id}/cancel")
  @Transactional
  void cancel(@PathVariable UUID id) {
    guard.write(Permission.BILLING_WRITE);
    jdbc.sql("select id from invoice where id = ? for update").param(id).query().listOfRows();
    Map<String, Object> inv = invoice(id);
    if (((Number) inv.get("paid_amount")).longValue() > 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "결제된 청구서는 취소할 수 없습니다. 결제 취소 후 진행하세요.");
    }
    // 결제선생으로 보낸 미결제 청구서는 먼저 파기해 보호자가 결제하지 못하게 한다
    if (!paySsam.destroyIfPending(paySsam.stored(), inv)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, PAID_AT_PAYSSAM);
    }
    jdbc.sql(
            "update invoice set status = 'CANCELED', updated_at = now() where id = ? and status in ('UNPAID')")
        .param(id)
        .update();
  }

  /** 현장 수납 (현금·계좌이체·카드 단말기 등). 남은 금액보다 많이 받을 수 없다 */
  @PostMapping("/invoices/{id}/payments")
  @Transactional
  void pay(@PathVariable UUID id, @Valid @RequestBody Payment r) {
    CurrentUser user = guard.write(Permission.PAYMENT_WRITE);
    jdbc.sql("select id from invoice where id = ? for update").param(id).query().listOfRows();
    Map<String, Object> inv = invoice(id);
    String status = (String) inv.get("status");
    if (!"UNPAID".equals(status) && !"PARTIAL".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "수납할 수 없는 청구서입니다 (" + status + ").");
    }
    long remaining =
        ((Number) inv.get("total_amount")).longValue()
            - ((Number) inv.get("paid_amount")).longValue();
    if (r.amount() > remaining) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "남은 청구 금액(" + won(remaining) + ")보다 많이 수납할 수 없습니다.");
    }
    // 현장에서 받으면 결제선생으로 보낸 청구서는 파기한다 (이중 결제 방지)
    if (!paySsam.destroyIfPending(paySsam.stored(), inv)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, PAID_AT_PAYSSAM);
    }
    OffsetDateTime paidAt = paidAt(r.paidAt());
    jdbc.sql(
            """
            insert into tuition_payment (tenant_id, invoice_id, method, channel, amount, status, payer_name, received_by, paid_at)
            values (?, ?, ?, 'OFFLINE', ?, 'PAID', ?, ?, ?)
            """)
        .params(
            user.tenantId(),
            id,
            r.method(),
            r.amount(),
            blank(r.payerName()),
            user.memberId(),
            paidAt)
        .update();
    jdbc.sql(
            """
            update invoice set paid_amount = paid_amount + ?,
                   status = case when paid_amount + ? >= total_amount then 'PAID' else 'PARTIAL' end, updated_at = now()
             where id = ?
            """)
        .params(r.amount(), r.amount(), id)
        .update();
  }

  /** 청구서 발송 전 확인: 학원 설정(수납 알림)의 발송 방법·문구로 받는 사람별 메시지를 만들어 보여 준다 (보내지 않음) */
  @PostMapping("/invoices/send/preview")
  @Transactional(readOnly = true)
  Preview sendPreview(@Valid @RequestBody Ids r) {
    guard.read(Permission.BILLING_READ);
    BillingMessages.Setting setting = billingMessages.load(BillingMessages.INVOICE_SEND);
    List<Outgoing> list = r.ids().stream().map(this::invoiceOutgoing).toList();
    Optional<PaySsam.Config> pay = paySsam.active();
    if (pay.isPresent() && pay.get().talk()) {
      return paySsamPreview(list);
    }
    if (pay.isPresent()) {
      // URL 방식: 결제선생 결제 링크를 수납 알림 문구의 #{결제링크}로 보낸다
      boolean hasLink = TemplateText.variables(setting.content()).contains("결제링크");
      list =
          list.stream()
              .map(
                  o -> {
                    Map<String, String> values = new LinkedHashMap<>(o.values());
                    values.put("결제링크", "(결제선생 결제 링크)");
                    String reason = o.reason() != null ? o.reason() : hasLink ? null : NO_PAY_LINK;
                    return o.with(values, reason);
                  })
              .toList();
    }
    return preview(setting, list);
  }

  /** 결제선생 알림톡(TALK) 방식: 결제선생이 보호자에게 모바일 청구서를 보낸다 (쌤포인트 차감, 학원 문자 포인트는 쓰지 않음) */
  private Preview paySsamPreview(List<Outgoing> list) {
    String template = "#{학생명} · #{제목} #{금액}원 · 납부기한 #{기한}";
    List<PreviewItem> items =
        list.stream()
            .map(
                o ->
                    new PreviewItem(
                        o.refId(),
                        o.studentName(),
                        o.guardianName(),
                        o.phone() == null ? null : Masking.phone(o.phone()),
                        TemplateText.render(template, used(template, o.values())),
                        o.reason() == null,
                        o.reason()))
            .toList();
    int sendable = (int) items.stream().filter(PreviewItem::sendable).count();
    return new Preview(
        BillingMessages.INVOICE_SEND, "PAYSSAM", null, template, items, sendable, sendable, 0);
  }

  /** 결제선생 청구서 상태를 조회해 반영한다 (콜백을 못 받았을 때). 상태 W/F/C/D를 돌려준다 */
  @PostMapping("/invoices/{id}/payssam/sync")
  @Transactional
  Map<String, String> syncPaySsam(@PathVariable UUID id) {
    guard.write(Permission.PAYMENT_WRITE);
    jdbc.sql("select id from invoice where id = ? for update").param(id).query().listOfRows();
    Map<String, Object> inv = invoice(id);
    if (inv.get("payssam_bill_id") == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "결제선생으로 보낸 청구서가 아닙니다.");
    }
    PaySsam.Config c =
        paySsam
            .stored()
            .orElseThrow(
                () ->
                    new BusinessException(
                        ErrorCode.INVALID_STATE, "학원 설정 > 결제선생에 API Key·코드를 먼저 저장하세요."));
    return Map.of("state", paySsam.sync(c, inv));
  }

  /** 청구서 발송: 기본 보호자에게 수납 알림 설정의 방법(문자/알림톡)·문구로 청구 안내 (1건 1P). 보낸 수를 돌려준다 */
  @PostMapping("/invoices/send")
  @Transactional
  int send(@Valid @RequestBody Ids r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    int sent = 0;
    String error = null;
    boolean billed = false;
    for (UUID id : r.ids()) {
      SendOutcome out = sendInvoice(user, id);
      sent += out.sent() ? 1 : 0;
      billed |= out.billed();
      error = error == null ? out.error() : error;
    }
    // 하나도 못 보냈고 결제선생에 새로 만든 청구서도 없으면 사유를 알려 준다 (만든 것이 있으면 롤백하지 않는다)
    if (sent == 0 && !billed && error != null) {
      throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_ERROR, error);
    }
    return sent;
  }

  // =====================================================================
  // 월별 수납 (회계 관리 > 월별 수납): 학생별 받아야 할 수강료와 납부금액을 바로 입력해 납부완료 처리
  // =====================================================================
  private static final String ADJUST = "수납 조정";

  @GetMapping("/billing/collections")
  @Transactional(readOnly = true)
  List<CollectRow> collections(@RequestParam String month) {
    guard.read(Permission.PAYMENT_WRITE);
    YearMonth ym = YearMonth.parse(month);
    List<CollectRow> rows = new ArrayList<>();
    for (Map<String, Object> s :
        jdbc.sql(
                """
                select s.id, s.student_no, s.name, s.grade, s.enrolled_on, i.id as invoice_id, i.status, i.total_amount, i.paid_amount,
                       coalesce((select sum(it.discount_amount) from invoice_item it
                                  where it.invoice_id = i.id and it.description = ? and it.unit_price = 0), 0) as adjusted,
                       (select string_agg(it.description, ', ' order by it.description) from invoice_item it
                         where it.invoice_id = i.id and not (it.description = ? and it.unit_price = 0)) as invoice_items,
                       (select max(p.paid_at) from tuition_payment p where p.invoice_id = i.id and p.status = 'PAID') as paid_at,
                       (select coalesce(sum(p.amount), 0) from tuition_payment p
                         where p.invoice_id = i.id and p.cash_receipt and p.status in ('PAID', 'PARTIALLY_REFUNDED')) as receipt_amount
                  from student s
                  left join invoice i on i.student_id = s.id and i.billing_month = ? and i.source = 'MONTHLY_BATCH' and i.status <> 'CANCELED'
                 where s.status = 'ENROLLED' or i.id is not null
                 order by s.student_no
                """)
            .params(ADJUST, ADJUST, ym.atDay(1))
            .query()
            .listOfRows()) {
      UUID studentId = (UUID) s.get("id");
      UUID invoiceId = (UUID) s.get("invoice_id");
      if (invoiceId != null) {
        long adjusted = ((Number) s.get("adjusted")).longValue();
        rows.add(
            new CollectRow(
                studentId,
                (String) s.get("student_no"),
                (String) s.get("name"),
                nz((String) s.get("grade")),
                nz((String) s.get("invoice_items")),
                ((Number) s.get("total_amount")).longValue() + adjusted,
                ((Number) s.get("paid_amount")).longValue(),
                adjusted,
                (String) s.get("status"),
                invoiceId,
                s.get("paid_at") == null ? null : ((Timestamp) s.get("paid_at")).toInstant(),
                ((Number) s.get("receipt_amount")).longValue() > 0,
                ((Number) s.get("receipt_amount")).longValue()));
        continue;
      }
      Draft d = build(studentId, ym, date(s.get("enrolled_on")));
      rows.add(
          new CollectRow(
              studentId,
              (String) s.get("student_no"),
              (String) s.get("name"),
              nz((String) s.get("grade")),
              String.join(", ", d.items().stream().map(Item::description).toList()),
              d.total(),
              0,
              0,
              d.items().isEmpty() ? "NO_TUITION" : "NOT_ISSUED",
              null,
              null,
              false,
              0));
    }
    return rows;
  }

  @PostMapping("/billing/collections")
  @Transactional
  CollectRow collect(@Valid @RequestBody Collect r) {
    CurrentUser user = guard.write(Permission.PAYMENT_WRITE);
    YearMonth ym = YearMonth.parse(r.month());
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("invoice-batch:" + user.tenantId() + ":" + ym)
        .query()
        .listOfRows();
    Map<String, Object> student =
        jdbc
            .sql("select id, enrolled_on, branch_id from student where id = ?")
            .param(r.studentId())
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    UUID id =
        jdbc.sql(
                "select id from invoice where student_id = ? and billing_month = ? and source = 'MONTHLY_BATCH' and status <> 'CANCELED' for update")
            .params(r.studentId(), ym.atDay(1))
            .query(UUID.class)
            .optional()
            .orElse(null);
    if (id == null) {
      // 아직 청구서가 없으면 그 달 수강료로 청구서를 만들고 바로 수납한다
      guard.write(Permission.BILLING_WRITE);
      Draft d = build(r.studentId(), ym, date(student.get("enrolled_on")));
      if (d.items().isEmpty()) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED,
            ym.getMonthValue() + "월에 받을 수강료가 없습니다. 교육비 관리에서 먼저 수강료를 등록하세요.");
      }
      id = insert(user, r.studentId(), ym, LocalDate.now(KST), d, (UUID) student.get("branch_id"));
    }
    Map<String, Object> inv = invoice(id);
    String status = (String) inv.get("status");
    if (!"UNPAID".equals(status) && !"PARTIAL".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 납부완료된 청구서입니다.");
    }
    long remaining =
        ((Number) inv.get("total_amount")).longValue()
            - ((Number) inv.get("paid_amount")).longValue();
    if (r.amount() > remaining) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "받을 금액(" + won(remaining) + "원)보다 많이 납부할 수 없습니다.");
    }
    // 현장에서 받으면 결제선생으로 보낸 청구서는 파기한다 (이중 결제 방지)
    if (!paySsam.destroyIfPending(paySsam.stored(), inv)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, PAID_AT_PAYSSAM);
    }
    if (r.amount() > 0) {
      jdbc.sql(
              """
              insert into tuition_payment (tenant_id, invoice_id, method, channel, amount, status, received_by, paid_at, cash_receipt)
              values (?, ?, ?, 'OFFLINE', ?, 'PAID', ?, ?, ?)
              """)
          .params(
              user.tenantId(),
              id,
              r.method() == null || r.method().isBlank() ? "CASH" : r.method(),
              r.amount(),
              user.memberId(),
              paidAt(r.paidAt()),
              Boolean.TRUE.equals(r.cashReceipt()))
          .update();
    }
    long diff = remaining - r.amount();
    if (diff > 0) {
      jdbc.sql(
              """
              insert into invoice_item (tenant_id, invoice_id, description, quantity, unit_price, discount_amount, amount)
              values (?, ?, ?, 1, 0, ?, ?)
              """)
          .params(user.tenantId(), id, ADJUST, diff, -diff)
          .update();
    }
    jdbc.sql(
            """
            update invoice set paid_amount = paid_amount + ?, discount_amount = discount_amount + ?, total_amount = total_amount - ?,
                   status = 'PAID', updated_at = now()
             where id = ?
            """)
        .params(r.amount(), diff, diff, id)
        .update();
    UUID invoiceId = id;
    return collections(r.month()).stream()
        .filter(row -> invoiceId.equals(row.invoiceId()))
        .findFirst()
        .orElseThrow();
  }

  /**
   * 납부완료 취소. 현장 수납(OFFLINE)을 취소하고 '수납 조정' 감액을 지워 청구서를 미납으로 되돌린다. 온라인 결제나 환불이 섞인 청구서는 여기서 취소하지 않는다
   * (결제선생·청구서 화면에서 처리).
   */
  @PostMapping("/billing/collections/cancel")
  @Transactional
  CollectRow cancelCollect(@Valid @RequestBody CollectCancel r) {
    guard.write(Permission.PAYMENT_WRITE);
    jdbc.sql("select id from invoice where id = ? for update")
        .param(r.invoiceId())
        .query()
        .listOfRows();
    Map<String, Object> inv = invoice(r.invoiceId());
    if (!"MONTHLY_BATCH".equals(inv.get("source"))) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "청구서를 찾을 수 없습니다.");
    }
    String status = (String) inv.get("status");
    if (!"PAID".equals(status) && !"PARTIAL".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "납부완료 상태가 아니라 취소할 것이 없습니다.");
    }
    boolean blocked =
        jdbc.sql(
                """
                select exists (select 1 from tuition_payment where invoice_id = ?
                                 and (status in ('PARTIALLY_REFUNDED', 'REFUNDED')
                                      or (channel = 'ONLINE' and status = 'PAID')))
                """)
            .param(r.invoiceId())
            .query(Boolean.class)
            .single();
    if (blocked) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "온라인 결제나 환불 내역이 있는 청구서는 여기서 취소할 수 없습니다. 청구서 화면에서 처리하세요.");
    }
    long canceled =
        jdbc.sql(
                """
                with c as (
                  update tuition_payment set status = 'CANCELED', updated_at = now()
                   where invoice_id = ? and channel = 'OFFLINE' and status = 'PAID'
                  returning amount
                )
                select coalesce(sum(amount), 0) from c
                """)
            .param(r.invoiceId())
            .query(Long.class)
            .single();
    long adjusted =
        jdbc.sql(
                """
                with d as (
                  delete from invoice_item where invoice_id = ? and description = ? and unit_price = 0
                  returning discount_amount
                )
                select coalesce(sum(discount_amount), 0) from d
                """)
            .params(r.invoiceId(), ADJUST)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            update invoice set paid_amount = paid_amount - ?, discount_amount = discount_amount - ?, total_amount = total_amount + ?,
                   status = case when paid_amount - ? <= 0 then 'UNPAID' else 'PARTIAL' end, updated_at = now()
             where id = ?
            """)
        .params(canceled, adjusted, adjusted, canceled, r.invoiceId())
        .update();
    return collections(YearMonth.from(date(inv.get("billing_month"))).toString()).stream()
        .filter(row -> r.invoiceId().equals(row.invoiceId()))
        .findFirst()
        .orElseThrow();
  }

  @PutMapping("/billing/collections/cash-receipt")
  @Transactional
  CollectRow cashReceipt(@Valid @RequestBody CashReceipt r) {
    guard.write(Permission.PAYMENT_WRITE);
    LocalDate month =
        jdbc.sql("select billing_month from invoice where id = ? and source = 'MONTHLY_BATCH'")
            .param(r.invoiceId())
            .query(LocalDate.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "청구서를 찾을 수 없습니다."));
    int updated =
        jdbc.sql(
                """
                update tuition_payment set cash_receipt = ?, updated_at = now()
                 where invoice_id = ? and channel = 'OFFLINE' and status in ('PAID', 'PARTIALLY_REFUNDED')
                """)
            .params(r.issued(), r.invoiceId())
            .update();
    if (updated == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "현장에서 받은 수납 내역이 없어 현금영수증을 표시할 수 없습니다.");
    }
    return collections(YearMonth.from(month).toString()).stream()
        .filter(row -> r.invoiceId().equals(row.invoiceId()))
        .findFirst()
        .orElseThrow();
  }

  // =====================================================================
  // 월 일괄 청구
  // =====================================================================
  @GetMapping("/invoices/batch/preview")
  @Transactional(readOnly = true)
  List<BatchPreviewRow> preview(@RequestParam String month) {
    guard.read(Permission.BILLING_WRITE);
    YearMonth ym = YearMonth.parse(month);
    List<BatchPreviewRow> rows = new ArrayList<>();
    for (Map<String, Object> s : enrolledStudents()) {
      UUID studentId = (UUID) s.get("id");
      Draft d = build(studentId, ym, date(s.get("enrolled_on")));
      boolean exists = batchExists(studentId, ym);
      rows.add(
          new BatchPreviewRow(
              studentId,
              (String) s.get("name"),
              nz((String) s.get("grade")),
              String.join(", ", d.items().stream().map(Item::description).toList()),
              d.gross(),
              d.discount(),
              d.total(),
              d.items().isEmpty() ? "NO_TUITION" : exists ? "ALREADY_ISSUED" : "CREATE"));
    }
    return rows;
  }

  @PostMapping("/invoices/batch")
  @Transactional
  BatchResult runBatch(@Valid @RequestBody RunBatch r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    return runBatchFor(
        user,
        YearMonth.parse(r.month()),
        r.dueDate(),
        r.sendNow(),
        r.studentIds() == null ? null : Set.copyOf(r.studentIds()));
  }

  /**
   * 월 일괄 청구 본체. 화면과 자동 청구(BillingAutomationJob)가 함께 쓴다. 학원 트랜잭션 안에서 부른다.
   *
   * @param only null이면 재원생 전체, 아니면 고른 학생만
   */
  BatchResult runBatchFor(
      CurrentUser user, YearMonth ym, LocalDate dueDate, boolean sendNow, Set<UUID> only) {
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("invoice-batch:" + user.tenantId() + ":" + ym)
        .query()
        .listOfRows();
    int created = 0;
    int skipped = 0;
    int sent = 0;
    long total = 0;
    for (Map<String, Object> s : enrolledStudents()) {
      UUID studentId = (UUID) s.get("id");
      if (only != null && !only.contains(studentId)) {
        continue;
      }
      Draft d = build(studentId, ym, date(s.get("enrolled_on")));
      if (d.items().isEmpty() || batchExists(studentId, ym)) {
        skipped++;
        continue;
      }
      UUID id = insert(user, studentId, ym, dueDate, d, (UUID) s.get("branch_id"));
      created++;
      total += d.total();
      if (sendNow && sendInvoice(user, id).sent()) {
        sent++;
      }
    }
    return new BatchResult(created, skipped, total, sent);
  }

  // =====================================================================
  // 미납
  // =====================================================================
  @GetMapping("/invoices/overdue")
  @Transactional(readOnly = true)
  List<OverdueRow> overdue() {
    guard.read(Permission.BILLING_READ);
    LocalDate today = LocalDate.now(KST);
    return jdbc.sql(
            """
            select s.id, s.name, s.grade, g.name as guardian_name, g.phone_enc,
                   count(i.id) as invoices, sum(i.total_amount - i.paid_amount) as amount, min(i.due_date) as oldest_due,
                   max(i.last_reminded_at) as last_reminded,
                   (select string_agg(cg.name, ', ' order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                     where e.student_id = s.id and e.end_date is null) as classes
              from invoice i join student s on s.id = i.student_id
              left join lateral (select g.* from student_guardian sg join guardian g on g.id = sg.guardian_id
                                  where sg.student_id = s.id order by sg.is_primary desc limit 1) g on true
             where i.status in ('UNPAID', 'PARTIAL')
             group by s.id, s.name, s.grade, g.name, g.phone_enc
             order by min(i.due_date), sum(i.total_amount - i.paid_amount) desc
            """)
        .query(
            (rs, i) ->
                new OverdueRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    nz(rs.getString("grade")),
                    nz(rs.getString("guardian_name")),
                    rs.getBytes("phone_enc") == null
                        ? ""
                        : Masking.phone(cipher.decrypt(rs.getBytes("phone_enc"))),
                    rs.getInt("invoices"),
                    rs.getLong("amount"),
                    (int)
                        Math.max(
                            0,
                            ChronoUnit.DAYS.between(
                                rs.getObject("oldest_due", LocalDate.class), today)),
                    instant(rs.getTimestamp("last_reminded")),
                    nz(rs.getString("classes"))))
        .list();
  }

  /** 미납 안내: 학생마다 미납 합계를 기본 보호자에게 문자로 (1건 1P). 보낸 수를 돌려준다 */
  /** 미납 안내 발송 전 확인 (보내지 않음) */
  @PostMapping("/invoices/remind/preview")
  @Transactional(readOnly = true)
  Preview remindPreview(@Valid @RequestBody StudentIds r) {
    guard.read(Permission.BILLING_READ);
    BillingMessages.Setting setting = billingMessages.load(BillingMessages.INVOICE_REMIND);
    return preview(setting, r.studentIds().stream().map(this::remindOutgoing).toList());
  }

  @PostMapping("/invoices/remind")
  @Transactional
  int remind(@Valid @RequestBody StudentIds r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    return remindFor(user, r.studentIds());
  }

  /** 미납 안내 본체. 화면과 자동 미납 안내(BillingAutomationJob)가 함께 쓴다. 학원 트랜잭션 안에서 부른다. */
  int remindFor(CurrentUser user, List<UUID> studentIds) {
    BillingMessages.Setting setting = billingMessages.load(BillingMessages.INVOICE_REMIND);
    int sent = 0;
    for (UUID studentId : studentIds) {
      Outgoing o = remindOutgoing(studentId);
      if (o.reason() == null && enqueue(user, setting, o, "미납 안내") == null) {
        sent++;
        jdbc.sql(
                "update invoice set last_reminded_at = now() where student_id = ? and status in ('UNPAID', 'PARTIAL')")
            .param(studentId)
            .update();
      }
    }
    return sent;
  }

  // =====================================================================
  // 수납 내역
  // =====================================================================
  @GetMapping("/payments")
  @Transactional(readOnly = true)
  List<PaymentRow> payments(@RequestParam(required = false) String month) {
    guard.read(Permission.BILLING_READ);
    LocalDate start = month == null || month.isBlank() ? null : YearMonth.parse(month).atDay(1);
    return jdbc.sql(
            """
            select p.id, p.invoice_id, i.student_id, p.method, p.channel, p.amount, coalesce(p.paid_at, p.created_at) as paid_at,
                   p.status, coalesce(s.name, '(삭제된 학생)') as student_name, i.invoice_no, i.title, p.cash_receipt
              from tuition_payment p join invoice i on i.id = p.invoice_id left join student s on s.id = i.student_id
             where ?::date is null
                or (coalesce(p.paid_at, p.created_at) >= ?::date at time zone 'Asia/Seoul'
                    and coalesce(p.paid_at, p.created_at) < (?::date + interval '1 month') at time zone 'Asia/Seoul')
             order by coalesce(p.paid_at, p.created_at) desc
            """)
        .params(start, start, start)
        .query(
            (rs, i) ->
                new PaymentRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("invoice_id", UUID.class),
                    rs.getObject("student_id", UUID.class),
                    rs.getString("method"),
                    rs.getString("channel"),
                    rs.getLong("amount"),
                    instant(rs.getTimestamp("paid_at")),
                    "PAID".equals(rs.getString("status"))
                            || "PARTIALLY_REFUNDED".equals(rs.getString("status"))
                        ? "PAID"
                        : "CANCELED",
                    rs.getString("student_name"),
                    rs.getString("invoice_no"),
                    rs.getString("title"),
                    rs.getBoolean("cash_receipt")))
        .list();
  }

  // =====================================================================
  // 계산·저장
  // =====================================================================
  /** 청구 월에 유효한 학생 수강료 + 자동 할인 */
  Draft build(UUID studentId, YearMonth month, LocalDate enrolledOn) {
    LocalDate m = month.atDay(1);
    List<long[]> money = new ArrayList<>(); // [amount, discount]
    List<Object[]> meta = new ArrayList<>(); // [tuitionId, classGroupId, name]
    jdbc.sql(
            """
            select id, class_group_id, name, amount, discount_amount from student_tuition
             where student_id = ? and start_month <= ? and (end_month is null or end_month >= ?)
             order by class_group_id is null, created_at
            """)
        .params(studentId, m, m)
        .query()
        .listOfRows()
        .forEach(
            row -> {
              long amount = ((Number) row.get("amount")).longValue();
              money.add(
                  new long[] {
                    amount, Math.min(amount, ((Number) row.get("discount_amount")).longValue())
                  });
              meta.add(new Object[] {row.get("id"), row.get("class_group_id"), row.get("name")});
            });
    List<String> applied = new ArrayList<>();
    if (!money.isEmpty()) {
      long gross = money.stream().mapToLong(x -> x[0]).sum();
      for (Map<String, Object> p :
          jdbc.sql(
                  "select name, kind, discount_type, discount_value from discount_policy where active order by kind")
              .query()
              .listOfRows()) {
        String kind = (String) p.get("kind");
        boolean rate = "RATE".equals(p.get("discount_type"));
        long value = ((Number) p.get("discount_value")).longValue();
        int target = -1;
        long base = gross;
        if ("MULTI_CLASS".equals(kind)) {
          int seen = 0;
          for (int i = 0; i < meta.size(); i++) {
            if (meta.get(i)[1] != null && ++seen == 2) {
              target = i;
              base = money.get(i)[0];
              break;
            }
          }
        } else if ("LONG_TERM".equals(kind)) {
          if (enrolledOn != null && !enrolledOn.isAfter(m.minusYears(1))) {
            target = 0;
          }
        } else if ("SIBLING".equals(kind)) {
          boolean sibling =
              jdbc.sql(
                      """
                      select exists (select 1 from student_guardian a join student_guardian b on b.guardian_id = a.guardian_id
                                      join student o on o.id = b.student_id
                                     where a.student_id = ? and b.student_id <> ? and o.status = 'ENROLLED')
                      """)
                  .params(studentId, studentId)
                  .query(Boolean.class)
                  .single();
          if (sibling) {
            target = 0;
          }
        }
        if (target < 0) {
          continue;
        }
        long add = rate ? Math.round(base * value / 100.0 / 1000.0) * 1000 : value;
        long[] t = money.get(target);
        long capped = Math.min(t[0] - t[1], add);
        if (capped > 0) {
          t[1] += capped;
          applied.add((String) p.get("name"));
        }
      }
    }
    List<Item> items = new ArrayList<>();
    for (int i = 0; i < money.size(); i++) {
      items.add(
          new Item(
              (UUID) meta.get(i)[0],
              (UUID) meta.get(i)[1],
              (String) meta.get(i)[2],
              money.get(i)[0],
              money.get(i)[1]));
    }
    long gross = items.stream().mapToLong(Item::amount).sum();
    long discount = items.stream().mapToLong(Item::discount).sum();
    return new Draft(items, gross, discount, gross - discount, applied);
  }

  private UUID insert(
      CurrentUser user, UUID studentId, YearMonth ym, LocalDate due, Draft d, UUID branchId) {
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("invoice-no:" + user.tenantId() + ":" + ym)
        .query()
        .listOfRows();
    int seq =
        jdbc.sql(
                "select coalesce(max(substring(invoice_no from 9)::int), 0) + 1 from invoice where invoice_no like ? and invoice_no ~ '^\\d{4}-\\d{2}-\\d+$'")
            .param(ym + "-%")
            .query(Integer.class)
            .single();
    UUID id =
        jdbc.sql(
                """
                insert into invoice (tenant_id, branch_id, student_id, invoice_no, billing_month, source, title, gross_amount,
                                     discount_amount, total_amount, status, due_date, created_by)
                values (?, ?, ?, ?, ?, 'MONTHLY_BATCH', ?, ?, ?, ?, 'UNPAID', ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                branchId,
                studentId,
                ym + "-" + String.format("%04d", seq),
                ym.atDay(1),
                ym.getMonthValue() + "월 수강료",
                d.gross(),
                d.discount(),
                d.total(),
                due,
                user.memberId())
            .query(UUID.class)
            .single();
    for (Item it : d.items()) {
      jdbc.sql(
              """
              insert into invoice_item (tenant_id, invoice_id, class_group_id, description, quantity, unit_price, discount_amount,
                                        amount, discount_detail, student_tuition_id)
              values (?, ?, ?, ?, 1, ?, ?, ?, ?::jsonb, ?)
              """)
          .params(
              user.tenantId(),
              id,
              it.classGroupId(),
              it.description(),
              it.amount(),
              it.discount(),
              it.amount() - it.discount(),
              d.applied().isEmpty()
                  ? null
                  : JSON.writeValueAsString(Map.of("policies", d.applied())),
              it.studentTuitionId())
          .update();
    }
    return id;
  }

  /** 청구서 한 건 발송 결과. billed: 이번에 결제선생 청구서를 새로 만들었는지 */
  private record SendOutcome(boolean sent, boolean billed, String error) {
    static SendOutcome failed(String error) {
      return new SendOutcome(false, false, error);
    }
  }

  private SendOutcome sendInvoice(CurrentUser user, UUID id) {
    Outgoing o = invoiceOutgoing(id);
    if (o.reason() != null) {
      return SendOutcome.failed(o.reason());
    }
    BillingMessages.Setting setting = billingMessages.load(BillingMessages.INVOICE_SEND);
    Optional<PaySsam.Config> pay = paySsam.active();
    if (pay.isPresent()) {
      return sendPaySsam(user, pay.get(), setting, id, o);
    }
    String skip = enqueue(user, setting, o, "청구서 발송");
    if (skip != null) {
      return SendOutcome.failed(skip);
    }
    jdbc.sql("update invoice set sent_at = now() where id = ?").param(id).update();
    return new SendOutcome(true, false, null);
  }

  /**
   * 결제선생으로 청구서를 보낸다. 같은 금액의 미결제 결제선생 청구서가 이미 있으면 다시 만들지 않고 재발송(TALK)하거나 같은 링크를 보낸다(URL). 금액이 바뀌었으면
   * 기존 청구서를 파기하고 새로 만든다. 결제선생 오류는 이 청구서만 실패로 처리한다.
   */
  private SendOutcome sendPaySsam(
      CurrentUser user, PaySsam.Config c, BillingMessages.Setting setting, UUID id, Outgoing o) {
    if (!c.talk() && !TemplateText.variables(setting.content()).contains("결제링크")) {
      return SendOutcome.failed(NO_PAY_LINK);
    }
    boolean billed = false;
    try {
      Map<String, Object> inv = invoice(id);
      long remaining = PaySsam.remaining(inv);
      String url;
      boolean reuse =
          "W".equals(inv.get("payssam_state"))
              && inv.get("payssam_price") != null
              && ((Number) inv.get("payssam_price")).longValue() == remaining;
      if (reuse) {
        if (c.talk()) {
          paySsam.resend(c, inv);
        }
        url = (String) inv.get("payssam_url");
      } else {
        if (!paySsam.destroyIfPending(Optional.of(c), inv)) {
          return SendOutcome.failed(PAID_AT_PAYSSAM);
        }
        inv = invoice(id);
        if (PaySsam.remaining(inv) <= 0 || "PAID".equals(inv.get("status"))) {
          return SendOutcome.failed("이미 완납된 청구서");
        }
        url =
            paySsam
                .send(
                    c,
                    user.tenantId(),
                    inv,
                    o.studentName(),
                    o.phone(),
                    o.values().getOrDefault("학원명", ""))
                .url();
        billed = true;
      }
      if (!c.talk()) {
        Map<String, String> values = new LinkedHashMap<>(o.values());
        values.put("결제링크", url == null ? portalLink : url);
        String skip = enqueue(user, setting, o.with(values, null), "청구서 발송");
        if (skip != null) {
          return new SendOutcome(false, billed, skip);
        }
      }
      jdbc.sql("update invoice set sent_at = now() where id = ?").param(id).update();
      return new SendOutcome(true, billed, null);
    } catch (BusinessException ex) {
      return new SendOutcome(false, billed, ex.getMessage());
    }
  }

  /** 청구서 한 건의 받는 사람·변수 (보낼 수 없으면 사유) */
  private Outgoing invoiceOutgoing(UUID id) {
    Map<String, Object> inv = invoice(id);
    UUID studentId = (UUID) inv.get("student_id");
    String reason =
        "CANCELED".equals(inv.get("status"))
            ? "취소된 청구서"
            : "PAID".equals(inv.get("status")) ? "이미 완납된 청구서" : null;
    long amount =
        ((Number) inv.get("total_amount")).longValue()
            - ((Number) inv.get("paid_amount")).longValue();
    return outgoing(
        id,
        studentId,
        reason,
        Map.of(
            "제목",
            (String) inv.get("title"),
            "청구번호",
            (String) inv.get("invoice_no"),
            "금액",
            won(amount),
            "기한",
            inv.get("due_date").toString()));
  }

  /** 학생 한 명의 미납 안내 받는 사람·변수 */
  private Outgoing remindOutgoing(UUID studentId) {
    Map<String, Object> row =
        jdbc.sql(
                """
                select coalesce(sum(total_amount - paid_amount), 0) as amount, count(*) as n, min(due_date) as due
                  from invoice where student_id = ? and status in ('UNPAID', 'PARTIAL')
                """)
            .param(studentId)
            .query()
            .singleRow();
    int n = ((Number) row.get("n")).intValue();
    return outgoing(
        studentId,
        studentId,
        n == 0 ? "미납 청구서가 없습니다" : null,
        Map.of(
            "금액", won(((Number) row.get("amount")).longValue()),
            "건수", String.valueOf(n),
            "기한", n == 0 ? "" : date(row.get("due")).toString()));
  }

  /** 기본 보호자(정보성 알림 수신 동의) 찾기 + 공통 변수 */
  private Outgoing outgoing(UUID refId, UUID studentId, String reason, Map<String, String> vars) {
    var rows =
        jdbc.sql(
                """
                select st.name as student_name, g.id, g.name as guardian_name, g.phone_enc, g.phone_hash,
                       (select name from tenant where id = st.tenant_id) as academy
                  from student st
                  left join lateral (select g.* from student_guardian sg join guardian g on g.id = sg.guardian_id
                                      where sg.student_id = st.id and g.receive_info order by sg.is_primary desc limit 1) g on true
                 where st.id = ?
                """)
            .param(studentId)
            .query()
            .listOfRows();
    if (rows.isEmpty()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
    Map<String, Object> g = rows.getFirst();
    String studentName = (String) g.get("student_name");
    String guardianName = (String) g.get("guardian_name");
    String phone =
        g.get("phone_enc") == null
            ? null
            : cipher.decrypt((byte[]) g.get("phone_enc")).replaceAll("\\D", "");
    Map<String, String> values = new LinkedHashMap<>(vars);
    values.put("학원명", (String) g.get("academy"));
    values.put("학생명", studentName);
    values.put("보호자명", guardianName == null ? "" : guardianName);
    values.put("포털링크", portalLink);
    values.put("결제링크", portalLink);
    if (reason == null && phone == null) {
      reason = "보호자 연락처가 없거나 정보성 알림 수신을 거부했습니다";
    }
    return new Outgoing(
        refId,
        studentId,
        studentName,
        (UUID) g.get("id"),
        guardianName,
        phone,
        (String) g.get("phone_hash"),
        values,
        reason);
  }

  private Preview preview(BillingMessages.Setting setting, List<Outgoing> list) {
    boolean alimtalkMissing =
        "ALIMTALK".equals(setting.channel())
            && (setting.alimtalkTemplateCode() == null || setting.alimtalkContent() == null);
    List<PreviewItem> items =
        list.stream()
            .map(
                o -> {
                  String reason =
                      o.reason() != null
                          ? o.reason()
                          : alimtalkMissing ? "알림톡 템플릿이 설정되지 않았습니다" : null;
                  return new PreviewItem(
                      o.refId(),
                      o.studentName(),
                      o.guardianName(),
                      o.phone() == null ? null : Masking.phone(o.phone()),
                      TemplateText.render(setting.content(), used(setting.content(), o.values())),
                      reason == null,
                      reason);
                })
            .toList();
    return new Preview(
        setting.kind(),
        setting.channel(),
        setting.alimtalkTemplateCode(),
        setting.content(),
        items,
        (int) items.stream().filter(PreviewItem::sendable).count(),
        billingMessages.balance(),
        pointsRequired(setting.channel(), items));
  }

  /** 보낼 건마다 1건 단가(운영 콘솔 > 메시지 포인트)를 더한다. 학원 휴대폰 문자는 0 */
  private long pointsRequired(String channel, List<PreviewItem> items) {
    boolean sms = !"ALIMTALK".equals(channel);
    if (sms && messages.smsViaDevice()) {
      return 0;
    }
    return items.stream()
        .filter(PreviewItem::sendable)
        .mapToLong(i -> sms ? pricing.unitForText(i.content()) : pricing.unit("ALIMTALK"))
        .sum();
  }

  /** 문구에 쓰인 변수만 값으로 채운다 (없는 값은 빈칸) */
  private static Map<String, String> used(String content, Map<String, String> values) {
    Map<String, String> used = new LinkedHashMap<>();
    for (String name : TemplateText.variables(content)) {
      used.put(name, values.getOrDefault(name, ""));
    }
    return used;
  }

  /**
   * 수납 알림 설정의 방법·문구로 큐에 넣는다 (1건 1P).
   *
   * @return 보내지 못한 사유, 보냈으면 null
   */
  private String enqueue(
      CurrentUser user, BillingMessages.Setting setting, Outgoing o, String title) {
    AutoMessages.Result result =
        messages.enqueue(
            user.tenantId(),
            user.memberId(),
            new AutoMessages.Request(
                setting.kind(),
                "ALIMTALK".equals(setting.channel())
                    ? AutoMessages.Channel.ALIMTALK
                    : AutoMessages.Channel.SMS,
                setting.alimtalkTemplateCode(),
                title + " · " + o.studentName(),
                o.studentName() + " 보호자",
                setting.content(),
                o.values(),
                new AutoMessages.Recipient(
                    o.studentId(), o.guardianId(), o.phone(), o.phoneHash())));
    return result.queued() ? null : result.skipReason();
  }

  private List<InvoiceRow> query(String where, Object... params) {
    LocalDate today = LocalDate.now(KST);
    Map<UUID, List<Item>> items = new LinkedHashMap<>();
    jdbc.sql(
            "select invoice_id, student_tuition_id, class_group_id, description, unit_price * quantity as amount, discount_amount from invoice_item order by id")
        .query()
        .listOfRows()
        .forEach(
            row ->
                items
                    .computeIfAbsent((UUID) row.get("invoice_id"), k -> new ArrayList<>())
                    .add(
                        new Item(
                            (UUID) row.get("student_tuition_id"),
                            (UUID) row.get("class_group_id"),
                            (String) row.get("description"),
                            ((Number) row.get("amount")).longValue(),
                            ((Number) row.get("discount_amount")).longValue())));
    return jdbc.sql(
            """
            select i.*, coalesce(s.name, '(삭제된 학생)') as student_name, s.grade, g.phone_enc as guardian_phone
              from invoice i left join student s on s.id = i.student_id
              left join lateral (select g.phone_enc from student_guardian sg join guardian g on g.id = sg.guardian_id
                                  where sg.student_id = s.id order by sg.is_primary desc limit 1) g on true
            """
                + where)
        .params(params)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              String status = rs.getString("status");
              LocalDate due = rs.getObject("due_date", LocalDate.class);
              LocalDate billing = rs.getObject("billing_month", LocalDate.class);
              byte[] phone = rs.getBytes("guardian_phone");
              boolean unpaid = "UNPAID".equals(status) || "PARTIAL".equals(status);
              return new InvoiceRow(
                  id,
                  rs.getString("invoice_no"),
                  rs.getObject("student_id", UUID.class),
                  billing != null
                      ? YearMonth.from(billing).toString()
                      : YearMonth.from(rs.getTimestamp("issued_at").toInstant().atZone(KST))
                          .toString(),
                  rs.getString("title"),
                  rs.getLong("gross_amount"),
                  rs.getLong("discount_amount"),
                  rs.getLong("total_amount"),
                  rs.getLong("paid_amount"),
                  "PARTIALLY_REFUNDED".equals(status) ? "REFUNDED" : status,
                  due,
                  instant(rs.getTimestamp("issued_at")),
                  instant(rs.getTimestamp("sent_at")),
                  instant(rs.getTimestamp("last_reminded_at")),
                  items.getOrDefault(id, List.of()),
                  rs.getString("student_name"),
                  nz(rs.getString("grade")),
                  phone == null ? "" : Masking.phone(cipher.decrypt(phone)),
                  unpaid ? (int) Math.max(0, ChronoUnit.DAYS.between(due, today)) : 0,
                  rs.getString("payssam_state"),
                  rs.getString("payssam_url"),
                  instant(rs.getTimestamp("payssam_sent_at")));
            })
        .list();
  }

  private List<Map<String, Object>> enrolledStudents() {
    return jdbc.sql(
            "select id, name, grade, enrolled_on, branch_id from student where status = 'ENROLLED' order by student_no")
        .query()
        .listOfRows();
  }

  private boolean batchExists(UUID studentId, YearMonth ym) {
    return jdbc.sql(
            "select exists (select 1 from invoice where student_id = ? and billing_month = ? and source = 'MONTHLY_BATCH' and status <> 'CANCELED')")
        .params(studentId, ym.atDay(1))
        .query(Boolean.class)
        .single();
  }

  private Map<String, Object> invoice(UUID id) {
    return jdbc.sql("select * from invoice where id = ?").param(id).query().listOfRows().stream()
        .findFirst()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "청구서를 찾을 수 없습니다."));
  }

  private static OffsetDateTime paidAt(String value) {
    if (value == null || value.isBlank()) {
      return OffsetDateTime.now(KST);
    }
    if (value.length() == 10) {
      return LocalDate.parse(value).atTime(12, 0).atZone(KST).toOffsetDateTime();
    }
    return OffsetDateTime.ofInstant(Instant.parse(value), KST);
  }

  private static String won(long amount) {
    return NumberFormat.getNumberInstance(Locale.KOREA).format(amount);
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static LocalDate date(Object value) {
    return value instanceof java.sql.Date d ? d.toLocalDate() : (LocalDate) value;
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
