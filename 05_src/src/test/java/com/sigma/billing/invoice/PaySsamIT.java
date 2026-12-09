package com.sigma.billing.invoice;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제선생 연동: 학원 설정 → 연결 테스트 → 청구서 발송 → 결제 콜백(조회로 확인) → 온라인 수납, 위조 콜백 무시, 취소 시 파기. 가짜 결제선생 서버를 띄운다.
 */
class PaySsamIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  private static final JsonMapper JSON = JsonMapper.shared();

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;
  private HttpServer server;
  private final String suffix = String.format("%04d", System.nanoTime() % 10000);

  /** 가짜 결제선생: 받은 요청(경로, 본문)과 청구서 상태 */
  private final List<Map.Entry<String, JsonNode>> calls = new CopyOnWriteArrayList<>();

  private final Map<String, String> states = new ConcurrentHashMap<>();
  private final Map<String, String> prices = new ConcurrentHashMap<>();

  @BeforeEach
  void setUp() throws IOException {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/partner",
        exchange -> {
          String path = exchange.getRequestURI().getPath().substring("/partner".length());
          JsonNode body =
              JSON.readTree(
                  new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          calls.add(Map.entry(path, body));
          String billId = body.path("bill").path("billId").asString("");
          String data =
              switch (path) {
                case "/read/merchant/remain_count" -> "{\"balance\":1234}";
                case "/bill" -> {
                  states.put(billId, "W");
                  prices.put(billId, body.path("bill").path("price").asString());
                  yield "{\"billId\":\""
                      + billId
                      + "\",\"shortUrl\":\"https://pay.example/"
                      + billId
                      + "\"}";
                }
                case "/bill/read" ->
                    "{\"billId\":\""
                        + billId
                        + "\",\"apprState\":\""
                        + states.getOrDefault(billId, "W")
                        + "\",\"apprPrice\":\""
                        + prices.getOrDefault(billId, "0")
                        + "\",\"apprPayType\":\"1\",\"apprNum\":\"A123\",\"apprDt\":\"20261023101500\"}";
                case "/bill/destroy" -> {
                  states.put(billId, "D");
                  yield "{\"billId\":\"" + billId + "\"}";
                }
                default -> "{}";
              };
          byte[] out =
              ("{\"code\":\"0000\",\"message\":\"성공\",\"data\":" + data + "}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, out.length);
          exchange.getResponseBody().write(out);
          exchange.close();
        });
    server.start();
  }

  /** 데모 학원을 함께 쓰는 다른 테스트가 결제선생으로 발송하지 않도록 끈다 */
  @AfterEach
  void tearDown() {
    api.put("/api/v1/academy/settings/payssam", owner, settings(false));
    server.stop(0);
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  private Map<String, Object> settings(boolean enabled) {
    return Map.of(
        "enabled",
        enabled,
        "env",
        "PROD",
        "baseUrl",
        "http://127.0.0.1:" + server.getAddress().getPort() + "/partner",
        "apiKey",
        "test-api-key-1234",
        "member",
        "member-1",
        "merchant",
        "merchant-1",
        "sendType",
        "TALK",
        "billIssuer",
        "",
        "expireDays",
        14);
  }

  @Test
  @DisplayName("결제선생: 설정·연결 테스트 → 발송(해시·콜백 주소) → 콜백은 조회로 확인해 온라인 수납 (중복·위조 무시) → 취소하면 파기")
  void payssamFlow() {
    var saved = api.put("/api/v1/academy/settings/payssam", owner, settings(true));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((Boolean) saved.json("$.apiKey.configured")).isTrue();
    assertThat((String) saved.json("$.apiKey.last4")).isEqualTo("1234");
    assertThat(saved.body()).doesNotContain("test-api-key");
    String callbackUrl = saved.json("$.callbackUrl");
    String tenantId = callbackUrl.substring(callbackUrl.lastIndexOf('/') + 1);

    var test = api.post("/api/v1/academy/settings/payssam/test", owner, Map.of());
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    assertThat((String) test.json("$.message")).contains("1,234");

    // 청구서 두 건 (다른 테스트와 겹치지 않는 달)
    String month = YearMonth.now(ZoneId.of("Asia/Seoul")).plusMonths(5).toString();
    String a = newStudent("결제A" + suffix, "010-0005-" + suffix);
    String b = newStudent("결제B" + suffix, "010-0006-" + suffix);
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
                List.of(a, b)));
    assertThat((Integer) run.json("$.created")).as(run.body()).isEqualTo(2);
    String invA = invoiceId(month, "결제A" + suffix);
    String invB = invoiceId(month, "결제B" + suffix);

    // 발송 전 확인은 결제선생 채널
    var preview =
        api.post("/api/v1/academy/invoices/send/preview", owner, Map.of("ids", List.of(invA)));
    assertThat((String) preview.json("$.channel")).isEqualTo("PAYSSAM");

    var send = api.post("/api/v1/academy/invoices/send", owner, Map.of("ids", List.of(invA, invB)));
    assertThat(send.status()).as(send.body()).isEqualTo(200);
    assertThat(Integer.parseInt(send.body())).isEqualTo(2);
    List<JsonNode> bills =
        calls.stream().filter(c -> c.getKey().equals("/bill")).map(Map.Entry::getValue).toList();
    assertThat(bills).hasSize(2);
    JsonNode first = bills.getFirst();
    assertThat(first.path("apiKey").asString()).isEqualTo("test-api-key-1234");
    assertThat(first.path("member").asString()).isEqualTo("member-1");
    JsonNode bill = first.path("bill");
    assertThat(bill.path("sendType").asString()).isEqualTo("TALK");
    assertThat(bill.path("price").asString()).isEqualTo("250000");
    assertThat(bill.path("callbackUrl").asString())
        .endsWith("/api/v1/webhooks/payssam/" + tenantId);
    assertThat(bill.path("hash").asString())
        .isEqualTo(
            PaySsam.sha256(
                bill.path("billId").asString()
                    + ","
                    + bill.path("phone").asString()
                    + ","
                    + bill.path("price").asString()));
    String billA = billIdOf(invA);
    String billB = billIdOf(invB);

    // 위조 콜백: 결제선생 조회 결과가 미결제이므로 바뀌지 않는다
    var forged =
        api.post(
            "/api/v1/webhooks/payssam/" + tenantId,
            null,
            Map.of("billId", billB, "apprState", "F"));
    assertThat(forged.status()).as(forged.body()).isEqualTo(200);
    assertThat(statusOf(month, invB)).isEqualTo("UNPAID");

    // 실제 결제: 콜백 → 조회 확인 → 온라인 수납. 같은 콜백이 다시 와도 한 번만 기록
    states.put(billA, "F");
    for (int i = 0; i < 2; i++) {
      var cb = api.post("/api/v1/webhooks/payssam/" + tenantId, null, Map.of("billId", billA));
      assertThat(cb.status()).as(cb.body()).isEqualTo(200);
      assertThat((String) cb.json("$.code")).isEqualTo("0000");
    }
    assertThat(statusOf(month, invA)).isEqualTo("PAID");
    List<Map<String, Object>> payments =
        JsonPath.read(
            api.get("/api/v1/academy/payments", owner).body(),
            "$[?(@.invoiceId == '" + invA + "')]");
    assertThat(payments).hasSize(1);
    assertThat(payments.getFirst().get("channel")).isEqualTo("ONLINE");

    // 미결제 청구서 취소 → 결제선생 청구서 파기
    var cancel = api.post("/api/v1/academy/invoices/" + invB + "/cancel", owner, Map.of());
    assertThat(cancel.status()).as(cancel.body()).isEqualTo(200);
    assertThat(
            calls.stream()
                .anyMatch(
                    c ->
                        c.getKey().equals("/bill/destroy")
                            && c.getValue().path("bill").path("billId").asString().equals(billB)))
        .isTrue();
    assertThat(states.get(billB)).isEqualTo("D");
  }

  private String newStudent(String name, String phone) {
    List<Map<String, Object>> classes =
        JsonPath.read(
            api.get("/api/v1/academy/class-groups", owner).body(), "$[?(@.status == 'ACTIVE')]");
    String classId =
        classes.stream()
            .filter(c -> (Integer) c.get("enrolled") < (Integer) c.get("capacity") - 1)
            .map(c -> (String) c.get("id"))
            .findFirst()
            .orElseThrow();
    var res =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중3",
                "guardian",
                Map.of("name", "보호자", "phone", phone),
                "tuitions",
                List.of(Map.of("classGroupId", classId, "amount", 250000))));
    assertThat(res.status()).as(res.body()).isEqualTo(201);
    return res.json("$.id");
  }

  private Map<String, Object> invoice(String month, String q) {
    List<Map<String, Object>> rows =
        JsonPath.read(
            api.get("/api/v1/academy/invoices?month=" + month + "&q=" + q, owner).body(), "$");
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private String invoiceId(String month, String studentName) {
    return (String) invoice(month, studentName).get("id");
  }

  private String statusOf(String month, String invoiceId) {
    List<String> s =
        JsonPath.read(
            api.get("/api/v1/academy/invoices?month=" + month, owner).body(),
            "$[?(@.id == '" + invoiceId + "')].status");
    return s.getFirst();
  }

  private String billIdOf(String invoiceId) {
    // 청구서 화면 응답에는 결제선생 청구서 ID를 내보내지 않으므로 결제 링크(가짜 서버가 billId로 만든다)에서 꺼낸다
    List<String> url =
        JsonPath.read(
            api.get("/api/v1/academy/invoices", owner).body(),
            "$[?(@.id == '" + invoiceId + "')].payssamUrl");
    assertThat(url).hasSize(1);
    assertThat(url.getFirst()).startsWith("https://pay.example/");
    return url.getFirst().substring(url.getFirst().lastIndexOf('/') + 1);
  }
}
