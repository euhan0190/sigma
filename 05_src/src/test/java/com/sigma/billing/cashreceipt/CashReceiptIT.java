package com.sigma.billing.cashreceipt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 현금영수증(토스페이먼츠): 시크릿 키 설정 → 연결 테스트 → 현장 현금 수납에 발급(보호자 휴대폰) → 중복 발급 거절 → 승인 결과 새로고침 → 전액 취소. 가짜
 * 토스페이먼츠 서버를 띄운다.
 */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class CashReceiptIT extends IntegrationTestSupport {

  private static final String BASE = "/api/v1/academy/cash-receipts";
  private static final String SECRET = "test_sk_fake0000000000000000";
  private static final JsonMapper JSON = JsonMapper.shared();

  @Autowired WebApplicationContext context;
  @Autowired TossCashReceipts toss;

  private ApiClient api;
  private String owner;
  private HttpServer server;
  private final List<Map.Entry<String, JsonNode>> calls = new CopyOnWriteArrayList<>();
  private final List<String> auths = new CopyOnWriteArrayList<>();

  /** 가짜 토스: receiptKey → 발급 상태 */
  private final Map<String, String> issueStatus = new ConcurrentHashMap<>();

  @BeforeEach
  void setUp() throws IOException {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/cash-receipts",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          JsonNode body = JSON.readTree(raw.isBlank() ? "{}" : raw);
          calls.add(Map.entry(exchange.getRequestMethod() + " " + path, body));
          auths.add(exchange.getRequestHeaders().getFirst("Authorization"));
          String res;
          int code = 200;
          if ("GET".equals(exchange.getRequestMethod())) {
            StringBuilder data = new StringBuilder();
            issueStatus.forEach(
                (k, v) ->
                    data.append(data.isEmpty() ? "" : ",")
                        .append(
                            "{\"receiptKey\":\"%s\",\"issueStatus\":\"%s\",\"issueNumber\":\"123456789\",\"transactionType\":\"CONFIRM\"}"
                                .formatted(k, v)));
            res = "{\"hasNext\":false,\"lastCursor\":0,\"data\":[" + data + "]}";
          } else if (path.endsWith("/cancel")) {
            res =
                "{\"receiptKey\":\"cancel-%s\",\"issueStatus\":\"IN_PROGRESS\",\"transactionType\":\"CANCEL\"}"
                    .formatted(UUID.randomUUID());
          } else if (body.path("amount").asLong() > 9_000_000) {
            code = 400;
            res = "{\"code\":\"INVALID_REQUEST\",\"message\":\"잘못된 요청입니다.\"}";
          } else {
            String key = "rk-" + UUID.randomUUID();
            issueStatus.put(key, "IN_PROGRESS");
            res =
                ("{\"receiptKey\":\"%s\",\"issueNumber\":null,\"issueStatus\":\"IN_PROGRESS\",\"transactionType\":\"CONFIRM\","
                        + "\"receiptUrl\":\"https://dashboard.tosspayments.com/receipt/%s\",\"amount\":%d}")
                    .formatted(key, key, body.path("amount").asLong());
          }
          byte[] bytes = res.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(code, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    toss.baseUrl("http://127.0.0.1:" + server.getAddress().getPort());
  }

  @AfterEach
  void tearDown() {
    toss.baseUrl(TossCashReceipts.DEFAULT_BASE_URL);
    server.stop(0);
  }

  @Test
  @DisplayName("현장 현금 수납에 보호자 휴대폰으로 발급하고, 중복은 거절, 승인 새로고침 후 전액 취소한다")
  void issueRefreshCancel() {
    // 키 없이는 발급할 수 없다
    Response off =
        api.put(BASE + "/settings", owner, Map.of("enabled", false, "defaultType", "소득공제"));
    assertThat(off.status()).as(off.body()).isEqualTo(200);

    Response saved =
        api.put(
            BASE + "/settings",
            owner,
            Map.of("enabled", true, "defaultType", "소득공제", "secretKey", SECRET));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((Boolean) saved.json("$.testMode")).isTrue();
    assertThat((String) saved.json("$.keyLast4")).isEqualTo("0000");
    assertThat(saved.body()).doesNotContain(SECRET);

    Response test = api.post(BASE + "/settings/test", owner, Map.of());
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    assertThat(auths.getLast())
        .isEqualTo(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString((SECRET + ":").getBytes(StandardCharsets.UTF_8)));

    // 현장 현금 수납 한 건
    String suffix = UUID.randomUUID().toString().substring(0, 6);
    Response student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "현금영수" + suffix,
                "grade",
                "중1",
                "guardian",
                Map.of(
                    "name", "어머니", "phone", "010-7788-" + (1000 + (int) (Math.random() * 8999)))));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    String studentId = student.json("$.id");
    UUID tenantId =
        platformDb
            .jdbc()
            .sql("select tenant_id from student where id = ?::uuid")
            .param(studentId)
            .query(UUID.class)
            .single();
    UUID branchId =
        platformDb
            .jdbc()
            .sql("select id from branch where tenant_id = ? and is_default")
            .param(tenantId)
            .query(UUID.class)
            .single();
    UUID invoiceId =
        platformDb
            .jdbc()
            .sql(
                """
                insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title,
                                     gross_amount, discount_amount, total_amount, paid_amount, status, due_date)
                values (?, ?, ?::uuid, ?, 'MANUAL', '12월 수강료', 300000, 0, 300000, 300000, 'PAID', ?) returning id
                """)
            .params(tenantId, branchId, studentId, "CR-" + suffix, LocalDate.now())
            .query(UUID.class)
            .single();
    UUID paymentId =
        platformDb
            .jdbc()
            .sql(
                """
                insert into tuition_payment (tenant_id, invoice_id, method, channel, amount, status, paid_at)
                values (?, ?, 'CASH', 'OFFLINE', 300000, 'PAID', now()) returning id
                """)
            .params(tenantId, invoiceId)
            .query(UUID.class)
            .single();

    List<Map<String, Object>> candidates = api.get(BASE + "/candidates", owner).json("$");
    assertThat(candidates).anyMatch(c -> paymentId.toString().equals(c.get("paymentId")));

    Response issued = api.post(BASE, owner, Map.of("paymentId", paymentId.toString()));
    assertThat(issued.status()).as(issued.body()).isEqualTo(200);
    assertThat((String) issued.json("$.status")).isEqualTo("REQUESTED");
    assertThat((Integer) issued.json("$.amount")).isEqualTo(300000);
    assertThat((String) issued.json("$.identity")).startsWith("010-").contains("*");
    assertThat((Boolean) issued.json("$.testMode")).isTrue();
    String receiptId = issued.json("$.id");
    JsonNode sent = calls.getLast().getValue();
    assertThat(calls.getLast().getKey()).isEqualTo("POST /v1/cash-receipts");
    assertThat(sent.path("type").asString()).isEqualTo("소득공제");
    assertThat(sent.path("customerIdentityNumber").asString()).startsWith("0107788");
    assertThat(sent.path("orderName").asString()).isEqualTo("12월 수강료");
    assertThat(sent.path("orderId").asString()).matches("[A-Za-z0-9_=-]{6,64}");
    assertThat(
            platformDb
                .jdbc()
                .sql("select cash_receipt from tuition_payment where id = ?")
                .param(paymentId)
                .query(Boolean.class)
                .single())
        .isTrue();

    // 같은 수납에 두 번 발급할 수 없다
    Response again = api.post(BASE, owner, Map.of("paymentId", paymentId.toString()));
    assertThat(again.status()).isEqualTo(409);

    // 승인 결과 새로고침 (토스가 COMPLETED 로 확정)
    issueStatus.replaceAll((k, v) -> "COMPLETED");
    Response refreshed = api.post(BASE + "/refresh", owner, Map.of());
    assertThat(refreshed.status()).as(refreshed.body()).isEqualTo(200);
    List<Map<String, Object>> list = api.get(BASE, owner).json("$");
    Map<String, Object> row =
        list.stream().filter(r -> receiptId.equals(r.get("id"))).findFirst().orElseThrow();
    assertThat(row.get("status")).isEqualTo("ISSUED");
    assertThat(row.get("issueNumber")).isEqualTo("123456789");

    // 전액 취소 → 수납의 현금영수증 표시도 풀린다
    Response canceled = api.post(BASE + "/" + receiptId + "/cancel", owner, Map.of());
    assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
    assertThat((String) canceled.json("$.status")).isEqualTo("CANCELED");
    assertThat(calls.getLast().getKey()).endsWith("/cancel");
    assertThat(
            platformDb
                .jdbc()
                .sql("select cash_receipt from tuition_payment where id = ?")
                .param(paymentId)
                .query(Boolean.class)
                .single())
        .isFalse();
  }

  @Test
  @DisplayName("수납 없이 따로 발급: 번호가 없으면 자진발급, 토스 오류는 실패로 남기고 메시지를 돌려준다")
  void standaloneAndFailure() {
    api.put(
        BASE + "/settings",
        owner,
        Map.of("enabled", true, "defaultType", "소득공제", "secretKey", SECRET));
    Response self = api.post(BASE, owner, Map.of("amount", 15000, "orderName", "교재비 현금"));
    assertThat(self.status()).as(self.body()).isEqualTo(200);
    assertThat((String) self.json("$.identity")).contains("자진발급");
    assertThat(calls.getLast().getValue().path("customerIdentityNumber").asString())
        .isEqualTo("0100001234");

    Response badBiz =
        api.post(
            BASE,
            owner,
            Map.of("amount", 15000, "orderName", "교재비", "type", "지출증빙", "identity", "123"));
    assertThat(badBiz.status()).isEqualTo(400);

    Response failed = api.post(BASE, owner, Map.of("amount", 9_500_000, "orderName", "큰 금액"));
    assertThat(failed.status()).isEqualTo(502);
    assertThat(failed.body()).contains("잘못된 요청입니다");
    List<Map<String, Object>> list = api.get(BASE, owner).json("$");
    assertThat(list)
        .anyMatch(r -> "큰 금액".equals(r.get("orderName")) && "FAILED".equals(r.get("status")));
  }
}
