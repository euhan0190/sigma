package com.sigma.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * 알림톡 발송 전 과정: 운영자 연동 설정 → 학원 학생·템플릿 등록 → 발송 요청 → 큐 처리 → 대행사 호출 → 결과·포인트.
 *
 * <p>대행사는 FakeVendorServer로 흉내 낸다. NHN Cloud 공식 문서의 요청 형식(경로, X-Secret-Key, senderKey,
 * templateCode, recipientList)을 그대로 검증한다.
 */
class AlimtalkSendIT extends IntegrationTestSupport {

  static final FakeVendorServer NHN = new FakeVendorServer();

  @DynamicPropertySource
  static void vendor(DynamicPropertyRegistry registry) {
    registry.add("sigma.messaging.nhn-base-url", NHN::baseUrl);
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @AfterAll
  static void stop() {
    NHN.close();
  }

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String admin;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    owner = api.loginToTenant("owner", "owner123!");
    NHN.clear();
    NHN.respond(
        200, r -> nhnSuccess(JsonPath.<List<Object>>read(r.body(), "$.recipientList").size()));
    var saved =
        api.put(
            "/api/v1/platform/integrations/messaging",
            admin,
            Map.of(
                "vendor",
                "NHN_CLOUD",
                "apiKey",
                "APPKEY123",
                "apiSecret",
                "SECRET-xyz-9876",
                "smsSenderNumber",
                "1588-0000",
                "sharedChannelId",
                "@시그마알림",
                "sharedSenderKey",
                "a".repeat(36) + "7777",
                "smsFallback",
                true));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
  }

  private static String nhnSuccess(int count) {
    StringBuilder results = new StringBuilder();
    for (int i = 0; i < count; i++) {
      results
          .append(i == 0 ? "" : ",")
          .append("{\"recipientSeq\":")
          .append(i + 1)
          .append(",\"resultCode\":0,\"resultMessage\":\"SUCCESS\"}");
    }
    return "{\"header\":{\"resultCode\":0,\"resultMessage\":\"SUCCESS\",\"isSuccessful\":true},\"message\":{\"requestId\":\"REQ-1\",\"sendResults\":["
        + results
        + "]}}";
  }

  private String createStudent(String name, String guardianPhone) {
    var r =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중2",
                "guardian",
                Map.of("name", name + " 어머니", "phone", guardianPhone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    assertThat((String) r.json("$.guardianPhone")).contains("****");
    return r.json("$.id");
  }

  private String createTemplate() {
    var t =
        api.post(
            "/api/v1/academy/message-templates",
            owner,
            Map.of(
                "name",
                "결석 안내",
                "content",
                "[#{학원명}] #{학생명} 학생이 오늘 #{수업명} 수업에 출석하지 않았습니다.",
                "alimtalkTemplateCode",
                "ABSENT_01"));
    assertThat(t.status()).as(t.body()).isEqualTo(201);
    assertThat((List<String>) t.json("$.variables")).containsExactly("학원명", "학생명", "수업명");
    return t.json("$.id");
  }

  private long points() {
    return ((Number) api.get("/api/v1/academy/message-points", owner).json("$.balance"))
        .longValue();
  }

  @Test
  @DisplayName("연동 설정의 비밀 값은 저장 후 원문 대신 끝 4자리만 조회된다")
  void secretsAreMasked() {
    var view = api.get("/api/v1/platform/integrations/messaging", admin);
    assertThat(view.body()).doesNotContain("SECRET-xyz-9876").doesNotContain("aaaa7777");
    assertThat((String) view.json("$.apiSecret.last4")).isEqualTo("9876");
    assertThat((Boolean) view.json("$.sharedSenderKey.configured")).isTrue();
    byte[] stored =
        platformDb
            .jdbc()
            .sql("select api_secret_enc from messaging_setting")
            .query(byte[].class)
            .single();
    assertThat(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1))
        .doesNotContain("SECRET-xyz");
  }

  @Test
  @DisplayName("학생 보호자에게 알림톡 발송 → NHN Cloud 요청 형식 검증 → 결과·포인트 반영")
  void sendAlimtalkToGuardians() {
    String suffix = String.valueOf(System.nanoTime() % 10000);
    String studentId =
        createStudent(
            "김발송" + suffix, "010-2345-" + String.format("%04d", Integer.parseInt(suffix)));
    String templateId = createTemplate();
    long before = points();

    var estimate =
        api.post(
            "/api/v1/academy/message-sends/estimate",
            owner,
            Map.of(
                "templateId",
                templateId,
                "recipients",
                Map.of("scope", "STUDENTS", "studentIds", List.of(studentId))));
    assertThat((Integer) estimate.json("$.recipients")).isEqualTo(1);

    var send =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of(
                "templateId",
                templateId,
                "variables",
                Map.of("수업명", "중2 수학"),
                "recipients",
                Map.of("scope", "STUDENTS", "studentIds", List.of(studentId))));
    assertThat(send.status()).as(send.body()).isEqualTo(202);
    String sendId = send.json("$.id");
    assertThat(points()).isEqualTo(before - 1);

    assertThat(dispatcher.dispatchDue()).isGreaterThanOrEqualTo(1);

    // 대행사로 간 요청 (NHN Cloud 알림톡 v2.3)
    FakeVendorServer.Received req = NHN.received().getLast();
    assertThat(req.method()).isEqualTo("POST");
    assertThat(req.path()).isEqualTo("/alimtalk/v2.3/appkeys/APPKEY123/messages");
    assertThat(req.header("X-Secret-Key")).isEqualTo("SECRET-xyz-9876");
    assertThat(req.header("X-NC-API-IDEMPOTENCY-KEY")).startsWith(sendId);
    String body = req.body();
    assertThat((String) JsonPath.read(body, "$.senderKey")).endsWith("7777");
    assertThat((String) JsonPath.read(body, "$.templateCode")).isEqualTo("ABSENT_01");
    assertThat((String) JsonPath.read(body, "$.recipientList[0].recipientNo"))
        .matches("^0102345\\d{4}$");
    assertThat((String) JsonPath.read(body, "$.recipientList[0].templateParameter.학생명"))
        .isEqualTo("김발송" + suffix);
    assertThat((String) JsonPath.read(body, "$.recipientList[0].templateParameter.수업명"))
        .isEqualTo("중2 수학");
    assertThat((String) JsonPath.read(body, "$.recipientList[0].templateParameter.학원명"))
        .isEqualTo("시그마 수학·영어학원");
    assertThat((Boolean) JsonPath.read(body, "$.recipientList[0].resendParameter.isResend"))
        .isTrue();
    assertThat((String) JsonPath.read(body, "$.recipientList[0].resendParameter.resendSendNo"))
        .isEqualTo("15880000");
    assertThat((String) JsonPath.read(body, "$.recipientList[0].resendParameter.resendContent"))
        .contains("김발송" + suffix + " 학생이 오늘 중2 수학 수업에");

    var history = api.get("/api/v1/academy/message-sends", owner);
    assertThat((String) history.json("$[0].status")).isEqualTo("DONE");
    assertThat((Integer) history.json("$[0].success")).isEqualTo(1);
    var recipients = api.get("/api/v1/academy/message-sends/" + sendId + "/recipients", owner);
    assertThat((String) recipients.json("$[0].status")).isEqualTo("SENT");
    assertThat((String) recipients.json("$[0].phone")).contains("****");
    // 발송 이력에서 보낸 내용 확인: 원문(변수 그대로)과 수신자별 실제 문구
    assertThat((String) history.json("$[0].channel")).isEqualTo("ALIMTALK");
    assertThat((String) history.json("$[0].preview")).contains("#{학생명}").doesNotContain("\n");
    var detail = api.get("/api/v1/academy/message-sends/" + sendId, owner);
    assertThat(detail.status()).as(detail.body()).isEqualTo(200);
    assertThat((String) detail.json("$.content")).contains("#{학생명}");
    assertThat((String) detail.json("$.alimtalkTemplateCode")).isEqualTo("ABSENT_01");
    assertThat((String) recipients.json("$[0].content"))
        .contains("김발송" + suffix + " 학생이 오늘 중2 수학 수업에");
    assertThat(points()).isEqualTo(before - 1);
  }

  @Test
  @DisplayName("대행사가 수신자를 거절하면 실패로 기록하고 포인트를 돌려준다")
  void failedRecipientsAreRefunded() {
    String studentId = createStudent("이실패", "010-3456-7890");
    String templateId = createTemplate();
    long before = points();
    NHN.respond(
        200,
        r ->
            "{\"header\":{\"resultCode\":0,\"resultMessage\":\"SUCCESS\",\"isSuccessful\":true},\"message\":{\"requestId\":\"REQ-2\",\"sendResults\":[{\"recipientSeq\":1,\"resultCode\":-1016,\"resultMessage\":\"템플릿 불일치\"}]}}");
    api.post(
        "/api/v1/academy/message-sends",
        owner,
        Map.of(
            "templateId",
            templateId,
            "recipients",
            Map.of("scope", "STUDENTS", "studentIds", List.of(studentId))));
    dispatcher.dispatchDue();
    var history = api.get("/api/v1/academy/message-sends", owner);
    assertThat((String) history.json("$[0].status")).isEqualTo("FAILED");
    assertThat((String) history.json("$[0].errorMessage")).contains("-1016");
    assertThat(points()).isEqualTo(before);
  }

  @Test
  @DisplayName("대행사가 요청 자체를 거절하면(키 오류 등) 전체 실패 처리하고 포인트를 돌려준다")
  void vendorErrorFailsWholeSend() {
    String studentId = createStudent("박키오류", "010-4567-8901");
    String templateId = createTemplate();
    long before = points();
    NHN.respond(
        401,
        r ->
            "{\"header\":{\"resultCode\":-1000,\"resultMessage\":\"Invalid secret key\",\"isSuccessful\":false}}");
    api.post(
        "/api/v1/academy/message-sends",
        owner,
        Map.of(
            "templateId",
            templateId,
            "recipients",
            Map.of("scope", "STUDENTS", "studentIds", List.of(studentId))));
    dispatcher.dispatchDue();
    var history = api.get("/api/v1/academy/message-sends", owner);
    assertThat((String) history.json("$[0].status")).isEqualTo("FAILED");
    assertThat((String) history.json("$[0].errorMessage")).contains("Invalid secret key");
    assertThat(points()).isEqualTo(before);
  }

  @Test
  @DisplayName("포인트보다 많이 보낼 수 없고, 운영자가 충전하면 보낼 수 있다")
  void pointsLimitAndCharge() {
    String templateId = createTemplate();
    long balance = points();
    List<String> phones = new java.util.ArrayList<>();
    for (int i = 0; i < balance + 1; i++) {
      phones.add(String.format("010-9%03d-%04d", i / 1000, i % 10000));
    }
    var tooMany =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of(
                "templateId",
                templateId,
                "recipients",
                Map.of("scope", "PHONES", "phones", phones)));
    assertThat(tooMany.status()).isEqualTo(422);
    assertThat((String) tooMany.json("$.code")).isEqualTo("INSUFFICIENT_POINTS");

    String tenantId = api.get("/api/v1/auth/me", owner).json("$.tenant.id");
    var charge =
        api.post(
            "/api/v1/platform/tenants/" + tenantId + "/message-points",
            admin,
            Map.of("amount", 500, "memo", "테스트 충전"));
    assertThat(charge.status()).as(charge.body()).isEqualTo(200);
    assertThat(points()).isEqualTo(balance + 500);
  }

  @Test
  @DisplayName("문자 발송: 휴대폰이 없으면 대행사로 1건 1포인트, 90byte가 넘으면 LMS")
  void manualSmsViaVendor() {
    long before = points();
    Map<String, Object> request =
        Map.of(
            "channel",
            "SMS",
            "content",
            "[#{학원명}] 11월 시간표가 바뀝니다. 월·수·금 반은 오후 4시, 화·목 반은 오후 5시에 시작합니다. 확인 부탁드립니다.",
            "recipients",
            Map.of("scope", "PHONES", "phones", List.of("010-5555-0001", "010-5555-0002")));
    var estimate = api.post("/api/v1/academy/message-sends/estimate", owner, request);
    assertThat(estimate.status()).as(estimate.body()).isEqualTo(200);
    assertThat((String) estimate.json("$.route")).isEqualTo("VENDOR");
    assertThat((Integer) estimate.json("$.points")).isEqualTo(2);

    var sent = api.post("/api/v1/academy/message-sends", owner, request);
    assertThat(sent.status()).as(sent.body()).isEqualTo(202);
    assertThat(points()).isEqualTo(before - 2);
    Map<String, Object> row =
        platformDb
            .jdbc()
            .sql(
                "select channel, route, template_id, points_reserved from message_send where id = ?")
            .param(UUID.fromString(sent.json("$.id")))
            .query()
            .singleRow();
    assertThat(row.get("channel")).isEqualTo("LMS");
    assertThat(row.get("route")).isEqualTo("VENDOR");
    assertThat(row.get("template_id")).isNull();
    // 다른 테스트의 큐 처리에 섞이지 않도록 취소 (차감한 2포인트를 돌려준다)
    var canceled =
        api.post("/api/v1/academy/message-sends/" + sent.json("$.id") + "/cancel", owner, Map.of());
    assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
    assertThat(points()).isEqualTo(before);

    // 발송 방식을 비워 두면 예전처럼 알림톡 (템플릿 필수)
    var noTemplate =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of("recipients", Map.of("scope", "PHONES", "phones", List.of("01055550003"))));
    assertThat(noTemplate.status()).isEqualTo(400);
  }

  @Test
  @DisplayName("운영 콘솔 테스트 발송은 공용 채널로 대행사에 실제 요청을 보낸다")
  void platformTestSend() {
    var result =
        api.post(
            "/api/v1/platform/integrations/messaging/test",
            admin,
            Map.of(
                "phone",
                "010-1234-0001",
                "templateCode",
                "TEST_01",
                "templateContent",
                "#{이름}님 연결 테스트입니다",
                "variables",
                Map.of("이름", "운영자")));
    assertThat(result.status()).as(result.body()).isEqualTo(200);
    assertThat((Boolean) result.json("$.ok")).isTrue();
    String body = NHN.received().getLast().body();
    assertThat((String) JsonPath.read(body, "$.templateCode")).isEqualTo("TEST_01");
    assertThat((String) JsonPath.read(body, "$.recipientList[0].templateParameter.이름"))
        .isEqualTo("운영자");
  }

  @Test
  @DisplayName("다른 학원의 발송 이력·템플릿은 보이지 않는다")
  void tenantIsolation() {
    createTemplate();
    UUID otherTenant = testData().academy("다른학원").tenantId();
    long visible =
        inTenant(
            otherTenant,
            () ->
                appJdbc().sql("select count(*) from message_template").query(Long.class).single());
    assertThat(visible).isZero();
  }
}
