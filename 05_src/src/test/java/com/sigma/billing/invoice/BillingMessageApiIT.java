package com.sigma.billing.invoice;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 수납 알림 설정(문자/알림톡·문구)과 청구서 발송·미납 안내의 발송 전 확인. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class BillingMessageApiIT extends IntegrationTestSupport {

  private static final String SETTINGS = "/api/v1/academy/settings/billing-messages";

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;
  private Academy demo;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    demo =
        platformDb
            .jdbc()
            .sql(
                """
                select m.tenant_id, b.id from tenant_member m
                  join user_account u on u.id = m.user_id
                  join branch b on b.tenant_id = m.tenant_id and b.is_default
                 where u.login_id = 'owner'
                """)
            .query((rs, i) -> new Academy(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
            .single();
  }

  /** 데모 학원을 다른 테스트와 함께 쓰므로 설정을 지우고 큐를 비운다 */
  @AfterEach
  void cleanUp() {
    platformDb
        .jdbc()
        .sql("delete from billing_message_setting where tenant_id = ?")
        .param(demo.tenantId())
        .update();
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  @Test
  @DisplayName("설정 전에는 기본 문구(문자), 알림톡은 템플릿 코드·본문이 필요하고 모르는 변수는 거부한다")
  void settings() {
    Response view = api.get(SETTINGS, owner);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((List<String>) view.json("$.settings[*].channel")).containsOnly("SMS");
    assertThat((List<Boolean>) view.json("$.settings[*].customized")).containsOnly(false);
    assertThat((List<String>) view.json("$.variables.INVOICE_SEND")).contains("포털링크", "청구번호");

    assertThat(
            api.put(
                    SETTINGS + "/INVOICE_SEND",
                    owner,
                    body("ALIMTALK", "[#{학원명}] 청구 안내", null, null))
                .status())
        .isEqualTo(400);
    assertThat(
            api.put(SETTINGS + "/INVOICE_SEND", owner, body("SMS", "#{없는변수} 안내", null, null))
                .status())
        .isEqualTo(400);
    assertThat(api.put(SETTINGS + "/UNKNOWN", owner, body("SMS", "x", null, null)).status())
        .isEqualTo(404);

    Response saved =
        api.put(
            SETTINGS + "/INVOICE_SEND",
            owner,
            body("ALIMTALK", "[#{학원명}] 문자 문구", "BILL_01", "[#{학원명}] #{학생명} #{금액}원 청구"));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((String) saved.json("$.settings[0].channel")).isEqualTo("ALIMTALK");
    assertThat((String) saved.json("$.settings[0].alimtalkTemplateCode")).isEqualTo("BILL_01");
    // 문자 문구는 알림톡으로 바꿔도 남는다
    assertThat((String) saved.json("$.settings[0].smsContent")).isEqualTo("[#{학원명}] 문자 문구");
  }

  @Test
  @DisplayName("발송 전 확인: 설정한 문구로 받는 사람별 메시지를 만들고, 보낼 수 없는 청구서는 사유를 준다")
  void sendPreview() {
    String studentName = "미리보기" + suffix();
    UUID student = createStudent(studentName, "010-0000-" + (1000 + (int) (Math.random() * 8999)));
    UUID noGuardian = testData().student(demo, "9" + (int) (Math.random() * 99999), "연락처없음");
    UUID unpaid = invoice(student, "UNPAID", 300_000);
    UUID paid = invoice(student, "PAID", 300_000);
    UUID orphan = invoice(noGuardian, "UNPAID", 100_000);

    api.put(
        SETTINGS + "/INVOICE_SEND",
        owner,
        body("SMS", "[#{학원명}] #{학생명} #{제목} #{금액}원 (#{청구번호}) #{포털링크}", null, null));

    Response r =
        api.post(
            "/api/v1/academy/invoices/send/preview",
            owner,
            Map.of("ids", List.of(unpaid, paid, orphan)));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((String) r.json("$.channel")).isEqualTo("SMS");
    assertThat((Integer) r.json("$.sendable")).isEqualTo(1);
    String content = r.json("$.items[0].content");
    assertThat(content).contains(studentName).contains("300,000원").contains("/#/portal/invoices");
    assertThat((String) r.json("$.items[0].phone")).contains("****");
    assertThat((String) r.json("$.items[1].reason")).contains("완납");
    assertThat((String) r.json("$.items[2].reason")).contains("연락처");

    // 미리보기는 보내지 않는다
    assertThat(sent(unpaid)).isFalse();
    Response sent =
        api.post("/api/v1/academy/invoices/send", owner, Map.of("ids", List.of(unpaid, paid)));
    assertThat(sent.body()).isEqualTo("1");
    assertThat(sent(unpaid)).isTrue();
    assertThat(sent(paid)).isFalse();
  }

  @Test
  @DisplayName("미납 안내 발송 전 확인은 미납 합계·건수로 문구를 만든다")
  void remindPreview() {
    String studentName = "미납안내" + suffix();
    UUID student = createStudent(studentName, "010-0000-" + (1000 + (int) (Math.random() * 8999)));
    invoice(student, "UNPAID", 200_000);
    invoice(student, "UNPAID", 150_000);
    api.put(
        SETTINGS + "/INVOICE_REMIND", owner, body("SMS", "#{학생명} 미납 #{건수}건 #{금액}원", null, null));

    Response r =
        api.post(
            "/api/v1/academy/invoices/remind/preview",
            owner,
            Map.of("studentIds", List.of(student)));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((String) r.json("$.items[0].content")).isEqualTo(studentName + " 미납 2건 350,000원");
  }

  private static Map<String, Object> body(
      String channel, String sms, String code, String alimtalk) {
    Map<String, Object> m = new HashMap<>();
    m.put("channel", channel);
    m.put("smsContent", sms);
    m.put("alimtalkTemplateCode", code);
    m.put("alimtalkContent", alimtalk);
    return m;
  }

  private UUID createStudent(String name, String guardianPhone) {
    Response r =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of("name", name, "guardian", Map.of("name", "보호자", "phone", guardianPhone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return UUID.fromString(r.json("$.id"));
  }

  private UUID invoice(UUID studentId, String status, long amount) {
    return platformDb
        .jdbc()
        .sql(
            """
            insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title, gross_amount, discount_amount,
                                 total_amount, paid_amount, status, due_date)
            values (?, ?, ?, ?, 'MANUAL', '10월 수강료', ?, 0, ?, ?, ?, ?) returning id
            """)
        .params(
            demo.tenantId(),
            demo.branchId(),
            studentId,
            "M-" + suffix(),
            amount,
            amount,
            "PAID".equals(status) ? amount : 0,
            status,
            LocalDate.now().plusDays(5))
        .query(UUID.class)
        .single();
  }

  private boolean sent(UUID invoiceId) {
    return platformDb
        .jdbc()
        .sql("select sent_at is not null from invoice where id = ?")
        .param(invoiceId)
        .query(Boolean.class)
        .single();
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
