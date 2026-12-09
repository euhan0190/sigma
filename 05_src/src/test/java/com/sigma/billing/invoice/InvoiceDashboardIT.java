package com.sigma.billing.invoice;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 월 일괄 청구 → 청구서·할인 → 현장 수납 → 미납·독촉 → 수납 내역, 대시보드 지표. */
class InvoiceDashboardIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  /** 청구서 발송·독촉 문자를 큐에서 비운다. 남겨 두면 다른 테스트의 발송 처리에서 포인트가 환불돼 잔액 검증이 어긋난다 */
  @AfterEach
  void drainQueue() {
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  private ApiClient api;
  private String owner;
  private final String suffix = String.format("%04d", System.nanoTime() % 10000);

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("월별 수납: 학생별 수강료가 나오고, 납부금액을 줄여 납부완료하면 차액은 수납 조정으로 감액된다")
  void monthlyCollection() {
    var student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "월수납" + suffix,
                "grade",
                "중1",
                "guardian",
                Map.of("name", "보호자", "phone", "010-0003-" + suffix),
                "tuitions",
                List.of(Map.of("name", "월 수강료", "amount", 250000))));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    String studentId = student.json("$.id");
    String month = YearMonth.now(ZoneId.of("Asia/Seoul")).toString();

    var list = api.get("/api/v1/academy/billing/collections?month=" + month, owner);
    assertThat(list.status()).as(list.body()).isEqualTo(200);
    List<Map<String, Object>> row =
        JsonPath.read(list.body(), "$[?(@.studentId == '" + studentId + "')]");
    assertThat(row).hasSize(1);
    assertThat(row.getFirst().get("state")).isEqualTo("NOT_ISSUED");
    long tuition = ((Number) row.getFirst().get("tuition")).longValue();
    assertThat(tuition).isEqualTo(250000);

    // 받을 금액보다 많이는 안 된다
    assertThat(
            api.post(
                    "/api/v1/academy/billing/collections",
                    owner,
                    Map.of("month", month, "studentId", studentId, "amount", tuition + 1))
                .status())
        .isEqualTo(400);

    var paid =
        api.post(
            "/api/v1/academy/billing/collections",
            owner,
            Map.of(
                "month",
                month,
                "studentId",
                studentId,
                "amount",
                200000,
                "method",
                "TRANSFER",
                "cashReceipt",
                true));
    assertThat(paid.status()).as(paid.body()).isEqualTo(200);
    assertThat((Boolean) paid.json("$.cashReceipt")).isTrue();
    assertThat(((Number) paid.json("$.cashReceiptAmount")).longValue()).isEqualTo(200000);
    assertThat((String) paid.json("$.state")).isEqualTo("PAID");
    assertThat(((Number) paid.json("$.paid")).longValue()).isEqualTo(200000);
    assertThat(((Number) paid.json("$.adjusted")).longValue()).isEqualTo(50000);
    assertThat(((Number) paid.json("$.tuition")).longValue()).isEqualTo(250000);
    String invoiceId = paid.json("$.invoiceId");
    assertThat(invoiceId).isNotBlank();

    // 현금영수증 체크 해제
    var off =
        api.put(
            "/api/v1/academy/billing/collections/cash-receipt",
            owner,
            Map.of("invoiceId", invoiceId, "issued", false));
    assertThat(off.status()).as(off.body()).isEqualTo(200);
    assertThat((Boolean) off.json("$.cashReceipt")).isFalse();
    assertThat(((Number) off.json("$.cashReceiptAmount")).longValue()).isZero();
    List<Map<String, Object>> pays =
        JsonPath.read(
            api.get("/api/v1/academy/payments?month=" + month, owner).body(),
            "$[?(@.studentId == '" + studentId + "')]");
    assertThat(pays).hasSize(1);
    assertThat(pays.getFirst().get("cashReceipt")).isEqualTo(false);

    // 잘못 입력했으면 납부완료 취소 → 미납·수강료 원래대로 → 다시 수납
    var canceled =
        api.post(
            "/api/v1/academy/billing/collections/cancel", owner, Map.of("invoiceId", invoiceId));
    assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
    assertThat((String) canceled.json("$.state")).isEqualTo("UNPAID");
    assertThat(((Number) canceled.json("$.paid")).longValue()).isZero();
    assertThat(((Number) canceled.json("$.adjusted")).longValue()).isZero();
    assertThat(((Number) canceled.json("$.tuition")).longValue()).isEqualTo(250000);
    var again =
        api.post(
            "/api/v1/academy/billing/collections",
            owner,
            Map.of("month", month, "studentId", studentId, "amount", 250000));
    assertThat(again.status()).as(again.body()).isEqualTo(200);
    assertThat((String) again.json("$.state")).isEqualTo("PAID");
    assertThat(((Number) again.json("$.paid")).longValue()).isEqualTo(250000);
    assertThat(((Number) again.json("$.adjusted")).longValue()).isZero();

    // 이미 납부완료된 달은 다시 처리하지 않는다
    assertThat(
            api.post(
                    "/api/v1/academy/billing/collections",
                    owner,
                    Map.of("month", month, "studentId", studentId, "amount", 0))
                .status())
        .isNotEqualTo(200);
  }

  @Test
  @DisplayName("학생 수강료로 월 일괄 청구 (2과목 할인 포함) → 다시 실행해도 중복 없음 → 부분 수납 → 미납 → 초과 수납·결제된 청구 취소 거부")
  void batchPaymentsOverdue() {
    // 반 2개를 수강하는 학생
    List<Map<String, Object>> classes =
        JsonPath.read(
            api.get("/api/v1/academy/class-groups", owner).body(), "$[?(@.status == 'ACTIVE')]");
    // 자리가 남은 반 두 개 (다른 테스트가 만든 정원 1명 반 등은 제외)
    List<String> classIds =
        classes.stream()
            .filter(c -> (Integer) c.get("enrolled") < (Integer) c.get("capacity") - 1)
            .map(c -> (String) c.get("id"))
            .limit(2)
            .toList();
    assertThat(classIds).hasSize(2);
    var student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "청구" + suffix,
                "grade",
                "중2",
                "guardian",
                Map.of("name", "보호자", "phone", "010-0002-" + suffix),
                "tuitions",
                List.of(
                    Map.of("classGroupId", classIds.get(0), "amount", 300000),
                    Map.of("classGroupId", classIds.get(1), "amount", 200000))));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    String studentId = student.json("$.id");

    String month = YearMonth.now(ZoneId.of("Asia/Seoul")).plusMonths(1).toString();
    var preview = api.get("/api/v1/academy/invoices/batch/preview?month=" + month, owner);
    assertThat(preview.status()).as(preview.body()).isEqualTo(200);
    List<Map<String, Object>> mine =
        JsonPath.read(preview.body(), "$[?(@.studentId == '" + studentId + "')]");
    assertThat(mine.getFirst().get("result")).isEqualTo("CREATE");
    assertThat(((Number) mine.getFirst().get("gross")).longValue()).isEqualTo(500000);
    assertThat(((Number) mine.getFirst().get("discount")).longValue()).isEqualTo(20000); // 2과목 할인

    LocalDate due = YearMonth.parse(month).atDay(10);
    var run =
        api.post(
            "/api/v1/academy/invoices/batch",
            owner,
            Map.of("month", month, "dueDate", due.toString(), "sendNow", false));
    assertThat(run.status()).as(run.body()).isEqualTo(200);
    assertThat((Integer) run.json("$.created")).isGreaterThan(0);
    var again =
        api.post(
            "/api/v1/academy/invoices/batch",
            owner,
            Map.of("month", month, "dueDate", due.toString(), "sendNow", false));
    assertThat((Integer) again.json("$.created")).isZero();

    List<Map<String, Object>> invoices =
        JsonPath.read(
            api.get("/api/v1/academy/invoices?month=" + month + "&q=청구" + suffix, owner).body(),
            "$");
    assertThat(invoices).hasSize(1);
    Map<String, Object> inv = invoices.getFirst();
    assertThat(((Number) inv.get("total")).longValue()).isEqualTo(480000);
    assertThat((String) inv.get("invoiceNo")).startsWith(month + "-");
    assertThat((List<?>) inv.get("items")).hasSize(2);
    String invoiceId = (String) inv.get("id");
    assertThat(api.get("/api/v1/academy/invoices/months", owner).body()).contains(month);

    // 부분 수납 → PARTIAL, 초과 수납은 거부
    var pay =
        api.post(
            "/api/v1/academy/invoices/" + invoiceId + "/payments",
            owner,
            Map.of("method", "CASH", "amount", 200000, "paidAt", LocalDate.now().toString()));
    assertThat(pay.status()).as(pay.body()).isEqualTo(200);
    var over =
        api.post(
            "/api/v1/academy/invoices/" + invoiceId + "/payments",
            owner,
            Map.of("method", "CASH", "amount", 300000));
    assertThat(over.status()).isEqualTo(400);
    List<Map<String, Object>> after =
        JsonPath.read(
            api.get("/api/v1/academy/invoices?month=" + month + "&q=청구" + suffix, owner).body(),
            "$");
    assertThat(after.getFirst().get("status")).isEqualTo("PARTIAL");
    assertThat(((Number) after.getFirst().get("paid")).longValue()).isEqualTo(200000);

    // 수납 내역
    List<Map<String, Object>> payments =
        JsonPath.read(
            api.get("/api/v1/academy/payments", owner).body(),
            "$[?(@.invoiceId == '" + invoiceId + "')]");
    assertThat(payments).hasSize(1);
    assertThat(payments.getFirst().get("channel")).isEqualTo("OFFLINE");

    // 미납 목록에 남은 금액
    List<Map<String, Object>> overdue =
        JsonPath.read(
            api.get("/api/v1/academy/invoices/overdue", owner).body(),
            "$[?(@.studentId == '" + studentId + "')]");
    assertThat(((Number) overdue.getFirst().get("amount")).longValue()).isEqualTo(280000);
    var remind =
        api.post(
            "/api/v1/academy/invoices/remind", owner, Map.of("studentIds", List.of(studentId)));
    assertThat(remind.status()).as(remind.body()).isEqualTo(200);

    // 결제된 청구서는 취소할 수 없다
    assertThat(
            api.post("/api/v1/academy/invoices/" + invoiceId + "/cancel", owner, Map.of()).status())
        .isEqualTo(409);
  }

  @Test
  @DisplayName("대시보드: 재원생·오늘 수업·출결·12개월 추이·반 충원율·최근 활동")
  void dashboard() {
    var d = api.get("/api/v1/academy/dashboard", owner);
    assertThat(d.status()).as(d.body()).isEqualTo(200);
    assertThat((Integer) d.json("$.enrolled")).isGreaterThan(0);
    assertThat((List<?>) d.json("$.enrolledTrend")).hasSize(12);
    assertThat((List<?>) d.json("$.monthlySales")).hasSize(12);
    assertThat((List<?>) d.json("$.collectionTrend")).hasSize(6);
    assertThat((List<?>) d.json("$.classFill")).isNotEmpty();
    assertThat((List<?>) d.json("$.activities")).isNotEmpty();
    assertThat(d.body()).contains("\"attendanceToday\"").contains("\"todayLessons\"");
  }

  @Test
  @DisplayName("개별 청구: studentIds로 고른 재원생만 청구서를 만들고, 나머지는 미청구로 남는다")
  void individualBilling() {
    List<Map<String, Object>> classes =
        JsonPath.read(
            api.get("/api/v1/academy/class-groups", owner).body(), "$[?(@.status == 'ACTIVE')]");
    String classId =
        classes.stream()
            .filter(c -> (Integer) c.get("enrolled") < (Integer) c.get("capacity") - 2)
            .map(c -> (String) c.get("id"))
            .findFirst()
            .orElseThrow();
    String a = newStudent("개별A" + suffix, "010-0003-" + suffix, classId);
    String b = newStudent("개별B" + suffix, "010-0004-" + suffix, classId);

    // 다른 테스트의 일괄 청구와 겹치지 않는 달
    String month = YearMonth.now(ZoneId.of("Asia/Seoul")).plusMonths(3).toString();
    var run =
        api.post(
            "/api/v1/academy/invoices/batch",
            owner,
            Map.of(
                "month",
                month,
                "dueDate",
                YearMonth.parse(month).atDay(10).toString(),
                "sendNow",
                false,
                "studentIds",
                List.of(a)));
    assertThat(run.status()).as(run.body()).isEqualTo(200);
    assertThat((Integer) run.json("$.created")).isEqualTo(1);

    String preview = api.get("/api/v1/academy/invoices/batch/preview?month=" + month, owner).body();
    assertThat(JsonPath.<List<String>>read(preview, "$[?(@.studentId == '" + a + "')].result"))
        .containsExactly("ALREADY_ISSUED");
    assertThat(JsonPath.<List<String>>read(preview, "$[?(@.studentId == '" + b + "')].result"))
        .containsExactly("CREATE");
  }

  private String newStudent(String name, String phone, String classId) {
    var res =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중1",
                "guardian",
                Map.of("name", "보호자", "phone", phone),
                "tuitions",
                List.of(Map.of("classGroupId", classId, "amount", 250000))));
    assertThat(res.status()).as(res.body()).isEqualTo(201);
    return res.json("$.id");
  }
}
