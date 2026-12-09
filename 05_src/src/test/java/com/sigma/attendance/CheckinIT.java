package com.sigma.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * 출결 등록 앱(키패드) 등하원: 학생 확인 → 등원·하원 기록 → 보호자 문자(NHN Cloud SMS) → 등하원 현황 → 수업 출결 연동.
 *
 * <p>NHN Cloud SMS v3.0 요청 형식(경로, X-Secret-Key, body·sendNo·recipientList)을 가짜 대행사로 검증한다.
 */
class CheckinIT extends IntegrationTestSupport {

  static final FakeVendorServer SMS = new FakeVendorServer();

  @DynamicPropertySource
  static void vendor(DynamicPropertyRegistry registry) {
    registry.add("sigma.messaging.nhn-sms-base-url", SMS::baseUrl);
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @AfterAll
  static void stop() {
    SMS.close();
  }

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    String admin = api.loginToPlatform("admin", "test-admin-1234");
    owner = api.loginToTenant("owner", "owner123!");
    SMS.clear();
    SMS.respond(
        200,
        r ->
            "{\"header\":{\"resultCode\":0,\"resultMessage\":\"SUCCESS\",\"isSuccessful\":true},"
                + "\"body\":{\"data\":{\"requestId\":\"SMS-REQ-1\",\"statusCode\":\"2\","
                + "\"sendResultList\":[{\"recipientNo\":\"x\",\"resultCode\":0,\"resultMessage\":\"SUCCESS\",\"recipientSeq\":1}]}}}");
    Map<String, Object> messaging = new HashMap<>();
    messaging.put("vendor", "NHN_CLOUD");
    messaging.put("apiKey", "APPKEY123");
    messaging.put("apiSecret", "SECRET-xyz-9876");
    messaging.put("smsSenderNumber", "1588-0000");
    messaging.put("smsFallback", true);
    messaging.put("smsAppKey", "SMSKEY77");
    messaging.put("smsSecret", "SMS-SECRET-4321");
    var saved = api.put("/api/v1/platform/integrations/messaging", admin, messaging);
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((String) saved.json("$.smsSecret.last4")).isEqualTo("4321");
    assertThat(saved.body()).doesNotContain("SMS-SECRET");
  }

  /** 다른 테스트에 영향이 없도록: 남은 발송 요청을 가짜 대행사로 모두 처리하고 등하원 알림을 끈다 */
  @AfterEach
  void cleanUp() {
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
    api.put(
        "/api/v1/academy/settings/checkin-notify",
        owner,
        Map.of(
            "channel", "NONE",
            "checkInContent", "[#{학원명}] #{학생명} 학생이 #{시각}에 등원했습니다.",
            "checkOutContent", "[#{학원명}] #{학생명} 학생이 #{시각}에 하원했습니다."));
  }

  private Map<String, String> createStudent(String name, String guardianPhone) {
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
    return Map.of("id", r.json("$.id"), "no", r.json("$.studentNo"));
  }

  private void useSms() {
    var r =
        api.put(
            "/api/v1/academy/settings/checkin-notify",
            owner,
            Map.of(
                "channel",
                "SMS",
                "checkInContent",
                "[#{학원명}] #{학생명} 학생 #{시각} 등원",
                "checkOutContent",
                "[#{학원명}] #{학생명} 학생 #{시각} 하원"));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
  }

  private long points() {
    return ((Number) api.get("/api/v1/academy/message-points", owner).json("$.balance"))
        .longValue();
  }

  private ApiClient.Response checkin(String studentNo, String direction) {
    return api.post(
        "/api/v1/academy/checkins", owner, Map.of("studentNo", studentNo, "direction", direction));
  }

  @Test
  @DisplayName("학생 번호로 등원 → 보호자 문자(NHN Cloud SMS) → 등하원 현황 반영, 2분 안 중복은 무시, 하원")
  void checkInSendsSmsAndShowsOnBoard() {
    useSms();
    String suffix = String.format("%04d", System.nanoTime() % 10000);
    var student = createStudent("이등원" + suffix, "010-3456-" + suffix);

    var lookup = api.get("/api/v1/academy/checkin/lookup?studentNo=" + student.get("no"), owner);
    assertThat(lookup.status()).as(lookup.body()).isEqualTo(200);
    assertThat((String) lookup.json("$.name")).isEqualTo("이등원" + suffix);
    assertThat((String) lookup.json("$.suggested")).isEqualTo("IN");

    long before = points();
    var in = checkin(student.get("no"), "IN");
    assertThat(in.status()).as(in.body()).isEqualTo(201);
    assertThat((String) in.json("$.notifyStatus")).isEqualTo("QUEUED");
    assertThat((Boolean) in.json("$.duplicate")).isFalse();
    assertThat(points()).isEqualTo(before - 1);

    // 다음 키패드 확인은 하원을 권한다
    assertThat(
            (String)
                api.get("/api/v1/academy/checkin/lookup?studentNo=" + student.get("no"), owner)
                    .json("$.suggested"))
        .isEqualTo("OUT");

    // 2분 안에 같은 버튼 → 새로 기록·발송하지 않음
    var again = checkin(student.get("no"), "IN");
    assertThat((Boolean) again.json("$.duplicate")).isTrue();
    assertThat((String) again.json("$.id")).isEqualTo(in.json("$.id"));
    assertThat(points()).isEqualTo(before - 1);

    assertThat(dispatcher.dispatchDue()).isGreaterThanOrEqualTo(1);
    FakeVendorServer.Received req = SMS.received().getLast();
    assertThat(req.path()).isEqualTo("/sms/v3.0/appKeys/SMSKEY77/sender/sms");
    assertThat(req.header("X-Secret-Key")).isEqualTo("SMS-SECRET-4321");
    assertThat((String) JsonPath.read(req.body(), "$.sendNo")).isEqualTo("15880000");
    assertThat((String) JsonPath.read(req.body(), "$.recipientList[0].recipientNo"))
        .isEqualTo("0103456" + suffix);
    assertThat((String) JsonPath.read(req.body(), "$.body"))
        .startsWith("[시그마 수학·영어학원] 이등원" + suffix + " 학생 ")
        .endsWith(" 등원")
        .doesNotContain("#{");

    var board = api.get("/api/v1/academy/checkins", owner);
    assertThat(board.status()).as(board.body()).isEqualTo(200);
    List<Map<String, Object>> rows =
        JsonPath.read(board.body(), "$.students[?(@.studentNo == '" + student.get("no") + "')]");
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst().get("state")).isEqualTo("IN");
    assertThat(rows.getFirst().get("checkInAt")).isNotNull();
    List<Map<String, Object>> events =
        JsonPath.read(board.body(), "$.events[?(@.studentNo == '" + student.get("no") + "')]");
    assertThat(events).hasSize(1);
    assertThat(events.getFirst().get("messageStatus")).isEqualTo("DONE");
    assertThat((String) board.json("$.notifyChannel")).isEqualTo("SMS");

    var out = checkin(student.get("no"), "OUT");
    assertThat(out.status()).as(out.body()).isEqualTo(201);
    List<Map<String, Object>> after =
        JsonPath.read(
            api.get("/api/v1/academy/checkins", owner).body(),
            "$.students[?(@.studentNo == '" + student.get("no") + "')]");
    assertThat(after.getFirst().get("state")).isEqualTo("OUT");
    assertThat(after.getFirst().get("checkOutAt")).isNotNull();

    // 출결 등록 앱의 최근 기록은 이름을 가린다
    var recent = api.get("/api/v1/academy/checkins/recent", owner);
    assertThat(recent.body()).doesNotContain("이등원" + suffix).contains("이*");
  }

  @Test
  @DisplayName("오늘 수업이 있으면 등원은 출석, 수업 중 하원은 조퇴로 수업 출결에 반영된다")
  void checkInMarksLessonAttendance() {
    String suffix = String.format("%04d", System.nanoTime() % 10000);
    var student = createStudent("박수업" + suffix, "010-4567-" + suffix);
    UUID studentId = UUID.fromString(student.get("id"));
    UUID lesson = lessonNow(studentId, suffix);

    var in = checkin(student.get("no"), "IN");
    assertThat(in.status()).as(in.body()).isEqualTo(201);
    assertThat((String) in.json("$.lessons[0].status")).isEqualTo("PRESENT");
    assertThat((String) in.json("$.lessons[0].className")).isEqualTo("중2 심화반 " + suffix);
    assertThat(attendance(lesson, studentId)).isEqualTo("PRESENT");

    var out = checkin(student.get("no"), "OUT");
    assertThat((String) out.json("$.lessons[0].status")).isEqualTo("EARLY_LEAVE");
    assertThat(attendance(lesson, studentId)).isEqualTo("EARLY_LEAVE");
  }

  @Test
  @DisplayName("퇴원 학생만 삭제되고, 삭제하면 상담·출결·보호자 정보가 지워지며 알림 이력은 개인정보만 지워진다")
  void deletingStudentRemovesAttendance() {
    String suffix = String.format("%04d", System.nanoTime() % 10000);
    useSms();
    var student = createStudent("삭제출결" + suffix, "010-6789-" + suffix);
    UUID studentId = UUID.fromString(student.get("id"));
    lessonNow(studentId, suffix);
    assertThat(checkin(student.get("no"), "IN").status()).isEqualTo(201);
    while (dispatcher.dispatchDue() > 0) {
      // 등원 알림 발송
    }
    assertThat(count("select count(*) from attendance where student_id = ?", studentId)).isOne();
    assertThat(count("select count(*) from checkin_log where student_id = ?", studentId)).isOne();
    assertThat(count("select count(*) from message_recipient where student_id = ?", studentId))
        .isOne();
    UUID sendId =
        platformDb
            .jdbc()
            .sql("select message_send_id from checkin_log where student_id = ?")
            .param(studentId)
            .query(UUID.class)
            .single();

    UUID guardianId =
        platformDb
            .jdbc()
            .sql("select guardian_id from student_guardian where student_id = ?")
            .param(studentId)
            .query(UUID.class)
            .single();
    var note =
        api.post(
            "/api/v1/academy/students/" + studentId + "/consult-notes",
            owner,
            Map.of("channel", "PHONE", "content", "퇴원 상담"));
    assertThat(note.status()).as(note.body()).isEqualTo(201);

    // 재원 학생은 삭제할 수 없다
    var refused = api.delete("/api/v1/academy/students/" + studentId, owner);
    assertThat(refused.status()).as(refused.body()).isEqualTo(409);
    assertThat(refused.body()).contains("퇴원 처리된 학생만");

    var withdraw =
        api.post(
            "/api/v1/academy/students/" + studentId + "/status-changes",
            owner,
            Map.of("toStatus", "WITHDRAWN", "effectiveOn", java.time.LocalDate.now().toString()));
    assertThat(withdraw.status()).as(withdraw.body()).isLessThan(300);

    var deleted = api.delete("/api/v1/academy/students/" + studentId, owner);
    assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);
    assertThat(api.get("/api/v1/academy/students/" + studentId, owner).status()).isEqualTo(404);
    assertThat(count("select count(*) from attendance where student_id = ?", studentId)).isZero();
    assertThat(count("select count(*) from checkin_log where student_id = ?", studentId)).isZero();
    assertThat(count("select count(*) from consultation_note where student_id = ?", studentId))
        .isZero();
    assertThat(count("select count(*) from student_status_history where student_id = ?", studentId))
        .isZero();
    assertThat(count("select count(*) from guardian where id = ?", guardianId)).isZero();
    // 발송 이력은 남되 학생 연결·연락처 해시·문구는 지워진다
    assertThat(count("select count(*) from message_recipient where message_send_id = ?", sendId))
        .isOne();
    assertThat(
            count(
                """
                select count(*) from message_recipient
                 where message_send_id = ? and student_id is null and guardian_id is null
                   and phone_hash is null and rendered_content = '(삭제된 학생)'
                """,
                sendId))
        .isOne();
  }

  private long count(String sql, UUID id) {
    return platformDb.jdbc().sql(sql).param(id).query(Long.class).single();
  }

  /** 학생을 새 반에 배정하고 지금 진행 중인 수업을 만든다 */
  private UUID lessonNow(UUID studentId, String suffix) {
    UUID tenantId =
        platformDb
            .jdbc()
            .sql("select tenant_id from student where id = ?")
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
    UUID subject =
        platformDb
            .jdbc()
            .sql("insert into subject (tenant_id, name) values (?, ?) returning id")
            .params(tenantId, "수학" + suffix)
            .query(UUID.class)
            .single();
    UUID course =
        platformDb
            .jdbc()
            .sql("insert into course (tenant_id, subject_id, name) values (?, ?, ?) returning id")
            .params(tenantId, subject, "중2 수학 " + suffix)
            .query(UUID.class)
            .single();
    UUID classGroup =
        platformDb
            .jdbc()
            .sql(
                "insert into class_group (tenant_id, branch_id, course_id, name, start_date) values (?, ?, ?, ?, current_date - 30) returning id")
            .params(tenantId, branchId, course, "중2 심화반 " + suffix)
            .query(UUID.class)
            .single();
    platformDb
        .jdbc()
        .sql(
            "insert into enrollment (tenant_id, student_id, class_group_id, start_date) values (?, ?, ?, current_date - 30)")
        .params(tenantId, studentId, classGroup)
        .update();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    return platformDb
        .jdbc()
        .sql(
            "insert into lesson (tenant_id, class_group_id, starts_at, ends_at) values (?, ?, ?, ?) returning id")
        .params(tenantId, classGroup, now.minusMinutes(5), now.plusMinutes(80))
        .query(UUID.class)
        .single();
  }

  private String attendance(UUID lessonId, UUID studentId) {
    return platformDb
        .jdbc()
        .sql("select status from attendance where lesson_id = ? and student_id = ?")
        .params(lessonId, studentId)
        .query(String.class)
        .single();
  }

  @Test
  @DisplayName("출결 설정: 하원 시 학습 등록 방식을 저장하면 키패드 확인 응답에 실린다")
  void checkinSettingFlowsToLookup() {
    String suffix = String.format("%04d", System.nanoTime() % 10000);
    var student = createStudent("설정학생" + suffix, "010-5678-" + suffix);
    try {
      var bad =
          api.put("/api/v1/academy/settings/checkin", owner, Map.of("studyOnCheckout", "MAYBE"));
      assertThat(bad.status()).isEqualTo(400);

      var saved =
          api.put("/api/v1/academy/settings/checkin", owner, Map.of("studyOnCheckout", "OFF"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      assertThat((String) saved.json("$.studyOnCheckout")).isEqualTo("OFF");
      assertThat(
              (String) api.get("/api/v1/academy/settings/checkin", owner).json("$.studyOnCheckout"))
          .isEqualTo("OFF");
      assertThat(
              (String)
                  api.get("/api/v1/academy/checkin/lookup?studentNo=" + student.get("no"), owner)
                      .json("$.studyOnCheckout"))
          .isEqualTo("OFF");
    } finally {
      api.put("/api/v1/academy/settings/checkin", owner, Map.of("studyOnCheckout", "REQUIRED"));
    }
  }

  @Test
  @DisplayName("없는 학생 번호는 404, 쓸 수 없는 변수가 든 문구는 저장하지 않는다")
  void rejectsUnknownStudentAndVariables() {
    var unknown = api.get("/api/v1/academy/checkin/lookup?studentNo=9999999", owner);
    assertThat(unknown.status()).isEqualTo(404);
    assertThat(unknown.body()).contains("9999999번을 찾을 수 없습니다");

    var bad =
        api.put(
            "/api/v1/academy/settings/checkin-notify",
            owner,
            Map.of(
                "channel", "SMS",
                "checkInContent", "#{학생명} #{수업명}",
                "checkOutContent", "#{학생명}"));
    assertThat(bad.status()).isEqualTo(400);
    assertThat(bad.body()).contains("#{수업명}");

    var alimtalkWithoutCode =
        api.put(
            "/api/v1/academy/settings/checkin-notify",
            owner,
            Map.of(
                "channel", "ALIMTALK",
                "checkInContent", "#{학생명} 등원",
                "checkOutContent", "#{학생명} 하원"));
    assertThat(alimtalkWithoutCode.status()).isEqualTo(400);
  }
}
