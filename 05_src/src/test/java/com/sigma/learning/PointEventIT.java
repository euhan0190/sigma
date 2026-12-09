package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학습 관리 > 이벤트관리: 포인트 이벤트 등록 → 과제·특별 포인트 적립 → 리포트·일별 적립현황 → 하원 시 표시. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class PointEventIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  @AfterEach
  void drain() {
    while (dispatcher.dispatchDue() > 0) {
      // 등하원 알림이 켜져 있어도 다른 테스트에 남기지 않는다
    }
  }

  @Test
  @DisplayName("이벤트 등록(기본 기준·출결화면 표기 N) → 과제·특별 포인트 → 리포트·일별 → 표기 Y면 하원 시 포인트")
  void flow() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    String suffix = String.valueOf(System.nanoTime() % 100000);
    var st =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "포인트" + suffix,
                "grade",
                "중1",
                "guardian",
                Map.of(
                    "name",
                    "보호자",
                    "phone",
                    "010-5555-" + String.format("%04d", Long.parseLong(suffix) % 10000))));
    assertThat(st.status()).as(st.body()).isEqualTo(201);
    String studentId = st.json("$.id");
    String studentNo = st.json("$.studentNo");
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    // 등록: 기준을 보내지 않으면 기본 기준, 출결화면 표기는 기본 N
    Map<String, Object> body = new HashMap<>();
    body.put("name", "크리스마스 선물 " + suffix);
    body.put("startDate", today.minusDays(3).toString());
    body.put("endDate", today.plusDays(10).toString());
    body.put("target", "SELECTED");
    body.put("studentIds", List.of(studentId));
    body.put(
        "rewards",
        List.of(
            Map.of("minPoints", 10, "maxPoints", 19, "gift", "사탕"),
            Map.of("minPoints", 20, "gift", "케이크")));
    var created = api.post("/api/v1/academy/point-events", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$");
    var detail = api.get("/api/v1/academy/point-events/" + id, owner);
    assertThat((Boolean) detail.json("$.showOnCheckout")).isFalse();
    // 출결 기준: 등원 1 + 본수업 4 + 클리닉 4
    assertThat((List<?>) detail.json("$.rules[?(@.kind == 'ATTENDANCE')]")).hasSize(9);
    assertThat((List<?>) detail.json("$.rules[?(@.lessonKind == 'CLINIC')]")).hasSize(4);
    assertThat((List<String>) detail.json("$.studentIds")).containsExactly(studentId);

    // 잘못된 기준: 출결 상태 중복 → 400
    Map<String, Object> bad = new HashMap<>(body);
    bad.put(
        "rules",
        List.of(
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "label", "출석", "points", 1),
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "label", "출석2", "points", 2)));
    assertThat(api.put("/api/v1/academy/point-events/" + id, owner, bad).status()).isEqualTo(400);

    // 과제 제출 → 과제 포인트 10
    Map<String, Object> asg = new HashMap<>();
    asg.put("studentIds", List.of(studentId));
    asg.put("title", "포인트 과제 " + suffix);
    asg.put("dueAt", Instant.now().plus(2, ChronoUnit.DAYS).toString());
    var a = api.post("/api/v1/academy/assignments", owner, asg);
    assertThat(a.status()).as(a.body()).isEqualTo(201);
    String asgId = a.json("$");
    var sub =
        api.put(
            "/api/v1/academy/assignments/" + asgId + "/submissions",
            owner,
            List.of(Map.of("studentId", studentId, "status", "SUBMITTED")));
    assertThat(sub.status()).as(sub.body()).isLessThan(300);

    // 특별 포인트: 기준 선택(기본 점수를 바꿔 7P)
    String ruleId = ((List<String>) detail.json("$.rules[?(@.kind == 'SPECIAL')].id")).getFirst();
    Map<String, Object> grant = new HashMap<>();
    grant.put("studentIds", List.of(studentId));
    grant.put("ruleId", ruleId);
    grant.put("points", 7);
    var g = api.post("/api/v1/academy/point-events/" + id + "/grants", owner, grant);
    assertThat(g.status()).as(g.body()).isEqualTo(201);

    // 리포트: 과제 10 + 특별 7 = 17 → '사탕', 다음 '케이크'(20)
    var report = api.get("/api/v1/academy/point-events/" + id + "/report", owner);
    assertThat(report.status()).as(report.body()).isEqualTo(200);
    Map<String, Object> row =
        ((List<Map<String, Object>>)
                report.json("$.students[?(@.studentId == '" + studentId + "')]"))
            .getFirst();
    assertThat(row)
        .containsEntry("assignmentPoints", 10)
        .containsEntry("specialPoints", 7)
        .containsEntry("total", 17)
        .containsEntry("gift", "사탕")
        .containsEntry("nextGift", "케이크")
        .containsEntry("nextPoints", 20);

    // 일별 적립현황: 오늘 17P
    var daily = api.get("/api/v1/academy/point-events/" + id + "/daily", owner);
    assertThat(daily.status()).as(daily.body()).isEqualTo(200);
    assertThat((List<Integer>) daily.json("$.days[?(@.day == '" + today + "')].total"))
        .containsExactly(17);
    assertThat((List<String>) daily.json("$.students['" + today + "'][*].studentId"))
        .containsExactly(studentId);
    var one = api.get("/api/v1/academy/point-events/" + id + "/students/" + studentId, owner);
    assertThat((Integer) one.json("$.total")).isEqualTo(17);
    assertThat((List<?>) one.json("$.daily")).hasSize(1);
    assertThat((List<?>) one.json("$.grants")).hasSize(1);

    // 표기 N: 하원해도 이 이벤트는 보이지 않는다
    assertThat(
            api.post(
                    "/api/v1/academy/checkins",
                    owner,
                    Map.of("studentNo", studentNo, "direction", "IN", "method", "MANUAL"))
                .status())
        .isEqualTo(201);
    var out1 =
        api.post(
            "/api/v1/academy/checkins",
            owner,
            Map.of("studentNo", studentNo, "direction", "OUT", "method", "MANUAL"));
    assertThat(out1.status()).as(out1.body()).isEqualTo(201);
    assertThat((List<?>) out1.json("$.points[?(@.eventId == '" + id + "')]")).isEmpty();

    // 반·수업이 없어도 등원한 날은 '등원' 10P → 과제 10 + 특별 7 + 등원 10 = 27
    assertThat(
            (Integer)
                api.get("/api/v1/academy/point-events/" + id + "/students/" + studentId, owner)
                    .json("$.total"))
        .isEqualTo(27);
    assertThat(
            (List<Integer>)
                api.get("/api/v1/academy/point-events/" + id + "/daily", owner)
                    .json("$.days[?(@.day == '" + today + "')].attendancePoints"))
        .containsExactly(10);

    // 표기 Y로 수정 → 하원(2분 안 다시 누름도) 시 이벤트명·현재·기준 포인트
    Map<String, Object> upd = new HashMap<>(body);
    upd.put("showOnCheckout", true);
    upd.put("showOnKiosk", true);
    upd.put("rules", detail.json("$.rules"));
    var u = api.put("/api/v1/academy/point-events/" + id, owner, upd);
    assertThat(u.status()).as(u.body()).isEqualTo(200);
    var out2 =
        api.post(
            "/api/v1/academy/checkins",
            owner,
            Map.of("studentNo", studentNo, "direction", "OUT", "method", "MANUAL"));
    Map<String, Object> p =
        ((List<Map<String, Object>>) out2.json("$.points[?(@.eventId == '" + id + "')]"))
            .getFirst();
    assertThat(p)
        .containsEntry("eventName", "크리스마스 선물 " + suffix)
        .containsEntry("points", 27)
        .containsEntry("basisPoints", 20)
        .containsEntry("gift", "케이크")
        .containsEntry("attendancePoints", 10)
        .containsEntry("todayAttendancePoints", 10)
        .containsEntry("assignmentPoints", 10)
        .containsEntry("specialPoints", 7);

    // 출결 등록 앱 Event 화면: 표시를 켠 이벤트의 기간과 전체 순위 (이름 가림, 선물은 내려가지 않는다)
    var board = api.get("/api/v1/academy/checkin/events", owner);
    assert board.status() == 200 : board.body();
    assertThat((List<String>) board.json("$.events[*].id")).contains(id);
    assertThat(board.body()).doesNotContain("케이크").doesNotContain("rewards");
    String masked = "포" + "*".repeat(("포인트" + suffix).length() - 2) + suffix.substring(suffix.length() - 1);
    assertThat((List<Integer>) board.json("$.ranking[?(@.name == '" + masked + "')].points")).containsExactly(27);
    assertThat(board.body()).doesNotContain("포인트" + suffix);

    // 기준을 고쳐도 특별 포인트 내역의 기준 연결은 남는다 (id로 수정)
    var again = api.get("/api/v1/academy/point-events/" + id + "/students/" + studentId, owner);
    assertThat((List<String>) again.json("$.grants[*].ruleLabel")).doesNotContainNull();

    // 특별 포인트 취소 → 20, 이벤트 삭제
    String grantId = ((List<String>) again.json("$.grants[*].id")).getFirst();
    assertThat(
            api.delete("/api/v1/academy/point-events/" + id + "/grants/" + grantId, owner).status())
        .isEqualTo(204);
    assertThat(
            (Integer)
                api.get("/api/v1/academy/point-events/" + id + "/students/" + studentId, owner)
                    .json("$.total"))
        .isEqualTo(20);
    // 출결 포인트 — 시간(분): 첫 등원 ~ 마지막 하원 분 × 1분당, 최대를 넘지 않음, 등원·하원 중 하나만 있으면 최소
    UUID sid = UUID.fromString(studentId);
    UUID tenantId =
        platformDb.jdbc().sql("select tenant_id from student where id = ?").param(sid).query(UUID.class).single();
    UUID branchId =
        platformDb
            .jdbc()
            .sql("select id from branch where tenant_id = ? and is_default")
            .param(tenantId)
            .query(UUID.class)
            .single();
    ZoneId kst = ZoneId.of("Asia/Seoul");
    // 어제 15:00 등원 ~ 15:40 하원(40분) → 40P, 그제 15:00 등원만 → 최소 7P, 3일 전 15:00~17:30(150분) → 최대 60P
    Object[][] logs = {
      {today.minusDays(1).atTime(15, 0), "IN"},
      {today.minusDays(1).atTime(15, 40), "OUT"},
      {today.minusDays(2).atTime(15, 0), "IN"},
      {today.minusDays(3).atTime(15, 0), "IN"},
      {today.minusDays(3).atTime(17, 30), "OUT"},
    };
    for (Object[] l : logs) {
      platformDb
          .jdbc()
          .sql(
              "insert into checkin_log (tenant_id, branch_id, student_id, direction, method, checked_at) values (?, ?, ?, ?, 'MANUAL', ?)")
          .params(
              tenantId,
              branchId,
              sid,
              l[1],
              java.sql.Timestamp.from(((java.time.LocalDateTime) l[0]).atZone(kst).toInstant()))
          .update();
    }
    Map<String, Object> stayRule = new HashMap<>();
    stayRule.put("kind", "ATTENDANCE");
    stayRule.put("code", "STAY_MINUTES");
    stayRule.put("label", "등원~하원 시간");
    stayRule.put("points", 1);
    stayRule.put("minPoints", 7);
    stayRule.put("maxPoints", 60);
    Map<String, Object> stay = new HashMap<>(body);
    stay.put("rules", List.of(stayRule));
    var st1 = api.put("/api/v1/academy/point-events/" + id, owner, stay);
    assertThat(st1.status()).as(st1.body()).isEqualTo(200);
    // 오늘은 등원·하원이 몇 초 차이 → 0P. 합계 40 + 7 + 60 = 107
    assertThat(
            (Integer)
                api.get("/api/v1/academy/point-events/" + id + "/students/" + studentId, owner)
                    .json("$.total"))
        .isEqualTo(107);
    assertThat(
            (List<Integer>)
                api.get("/api/v1/academy/point-events/" + id + "/daily", owner)
                    .json("$.days[?(@.day == '" + today.minusDays(2) + "')].attendancePoints"))
        .containsExactly(7);
    // 최소·최대 빠짐 / 최대 < 최소 → 400
    Map<String, Object> badStay = new HashMap<>(stayRule);
    badStay.remove("maxPoints");
    stay.put("rules", List.of(badStay));
    assertThat(api.put("/api/v1/academy/point-events/" + id, owner, stay).status()).isEqualTo(400);
    badStay.put("maxPoints", 3);
    stay.put("rules", List.of(badStay));
    assertThat(api.put("/api/v1/academy/point-events/" + id, owner, stay).status()).isEqualTo(400);

    // 같은 출결 상태라도 본수업·클리닉은 따로 둘 수 있다 (클리닉끼리 중복은 400)
    Map<String, Object> split = new HashMap<>(body);
    split.put(
        "rules",
        List.of(
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "lessonKind", "LESSON", "label", "본수업 출석", "points", 10),
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "lessonKind", "CLINIC", "label", "클리닉 출석", "points", 3)));
    var sp = api.put("/api/v1/academy/point-events/" + id, owner, split);
    assertThat(sp.status()).as(sp.body()).isEqualTo(200);
    assertThat((List<Integer>) sp.json("$.rules[?(@.lessonKind == 'CLINIC')].points")).containsExactly(3);
    split.put(
        "rules",
        List.of(
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "lessonKind", "CLINIC", "label", "a", "points", 1),
            Map.of("kind", "ATTENDANCE", "code", "PRESENT", "lessonKind", "CLINIC", "label", "b", "points", 2)));
    assertThat(api.put("/api/v1/academy/point-events/" + id, owner, split).status()).isEqualTo(400);

    assertThat(api.delete("/api/v1/academy/point-events/" + id, owner).status()).isEqualTo(204);
    assertThat(api.get("/api/v1/academy/point-events/" + id, owner).status()).isEqualTo(404);
  }
}
