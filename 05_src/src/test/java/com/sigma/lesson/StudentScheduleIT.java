package com.sigma.lesson;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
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

/** 수업 관리 > 수업시간관리: 반 없이 학생에게 바로 지정하는 주간 수업시간과 유효기간 */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudentScheduleIT extends IntegrationTestSupport {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @AfterEach
  void drain() {
    while (dispatcher.dispatchDue() > 0) {
      // 등원 알림이 큐에 남지 않도록
    }
  }

  @Test
  @DisplayName("수업시간을 지정하고, 적용 시작일로 변경하면 이전 수업시간은 전날까지로 이력에 남고, 기간 변경 뒤엔 원래 시간으로 돌아온다")
  void applyAndChangeWithValidity() {
    String id = createStudent("개인수업" + suffix()).get("id");
    LocalDate today = LocalDate.now(KST);
    String base = "/api/v1/academy/students/" + id + "/schedules";

    // 홍길동: 월 13:00, 수 13:00, 금 15:00 / 한 달 전부터 (종료일은 받지 않는다: validTo 를 보내도 무시)
    Map<String, Object> body =
        apply(
            today.minusDays(30),
            List.of(
                slot(1, "13:00", "15:00"), slot(3, "13:00", "15:00"), slot(5, "15:00", "17:00")));
    body.put("validTo", today.plusDays(300).toString());
    Response first = api.post(base, owner, body);
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    assertThat((List<Object>) first.json("$.personal")).hasSize(3);
    assertThat((List<Object>) first.json("$.personal[*].validTo")).containsOnlyNulls();

    // 다음 주부터 화 16:00 으로 신규 기입 → 이전 수업시간은 신규 기입 전날로 자동 종료
    LocalDate change = today.plusDays(7);
    Response changed = api.post(base, owner, apply(change, List.of(slot(2, "16:00", "18:00"))));
    assertThat(changed.status()).as(changed.body()).isEqualTo(200);
    assertThat((List<Object>) changed.json("$.personal")).hasSize(4);
    assertThat((List<String>) changed.json("$.personal[?(@.dayOfWeek != 2)].validTo"))
        .containsOnly(change.minusDays(1).toString());
    assertThat((List<Object>) changed.json("$.personal[?(@.dayOfWeek == 2)].validTo"))
        .containsExactly((Object) null);

    // 그다음 주부터 목 16:00 으로 다시 신규 기입 → 화요일 수업은 그 전날 종료
    LocalDate next = today.plusDays(14);
    Response again = api.post(base, owner, apply(next, List.of(slot(4, "16:00", "18:00"))));
    assertThat(again.status()).as(again.body()).isEqualTo(200);
    assertThat((List<String>) again.json("$.personal[?(@.dayOfWeek == 2)].validTo"))
        .containsExactly(next.minusDays(1).toString());

    // 목요일 줄을 화요일 같은 시각·겹치는 시작일로 직접 수정하면 거부
    String thursdayRow =
        ((List<String>) again.json("$.personal[?(@.dayOfWeek == 4)].id")).getFirst();
    Response overlap =
        api.put(
            "/api/v1/academy/student-schedules/" + thursdayRow,
            owner,
            Map.of(
                "dayOfWeek",
                2,
                "startTime",
                "16:00",
                "endTime",
                "18:00",
                "validFrom",
                change.toString()));
    assertThat(overlap.status()).as(overlap.body()).isEqualTo(409);

    // 목록: 오늘 기준 3개, 변경 예정 표시
    Response list = api.get("/api/v1/academy/student-schedules", owner);
    assertThat(list.status()).as(list.body()).isEqualTo(200);
    assertThat((List<Object>) list.json("$[?(@.id == '" + id + "')].personal[*]")).hasSize(3);
    assertThat((List<Boolean>) list.json("$[?(@.id == '" + id + "')].upcoming"))
        .containsExactly(true);

    // 다음 주 화요일 16:00 개인 수업 회차가 시간표에 생기고, 출결부에 학생이 있다
    LocalDate tuesday = change.with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.TUESDAY));
    Response lessons = api.get("/api/v1/academy/lessons?date=" + tuesday, owner);
    assertThat(lessons.status()).as(lessons.body()).isEqualTo(200);
    List<String> lessonIds =
        lessons.json(
            "$[?(@.classGroupId == null && @.startTime == '16:00' && @.endTime == '18:00')].id");
    assertThat(lessonIds).hasSize(1);
    assertThat(
            (List<String>) lessons.json("$[?(@.id == '" + lessonIds.getFirst() + "')].className"))
        .containsExactly("본수업");
    Response sheet =
        api.get("/api/v1/academy/lessons/" + lessonIds.getFirst() + "/attendance", owner);
    assertThat((List<String>) sheet.json("$[*].studentId")).contains(id);
  }

  @Test
  @DisplayName("오늘 개인 수업시간이 있는 학생이 등원하면 개인 수업 회차에 출석이 기록된다")
  void checkInMarksPersonalLesson() {
    Map<String, String> student = createStudent("개인등원" + suffix());
    LocalDate today = LocalDate.now(KST);
    Response applied =
        api.post(
            "/api/v1/academy/students/" + student.get("id") + "/schedules",
            owner,
            apply(today, List.of(slot(today.getDayOfWeek().getValue(), "00:00", "23:55"))));
    assertThat(applied.status()).as(applied.body()).isEqualTo(200);

    Response in =
        api.post(
            "/api/v1/academy/checkins",
            owner,
            Map.of("studentNo", student.get("no"), "direction", "IN"));
    assertThat(in.status()).as(in.body()).isEqualTo(201);
    assertThat((List<String>) in.json("$.lessons[*].className")).contains("본수업");
    assertThat(
            tenantCount(
                """
                select count(*) from attendance a join lesson l on l.id = a.lesson_id
                 where a.student_id = ? and l.class_group_id is null
                """,
                UUID.fromString(student.get("id"))))
        .isOne();
  }

  private long tenantCount(String sql, UUID studentId) {
    return platformDb.jdbc().sql(sql).param(studentId).query(Long.class).single();
  }

  private static Map<String, Object> apply(LocalDate from, List<Map<String, Object>> slots) {
    Map<String, Object> body = new HashMap<>();
    body.put("validFrom", from.toString());
    body.put("slots", slots);
    return body;
  }

  private static Map<String, Object> slot(int day, String start, String end) {
    return Map.of("dayOfWeek", day, "startTime", start, "endTime", end);
  }

  private static Map<String, Object> clinic(int day, String start, String end) {
    return Map.of("dayOfWeek", day, "startTime", start, "endTime", end, "kind", "CLINIC");
  }

  @Test
  @DisplayName("수업과 클리닉을 함께 지정하면 같은 시각 학생끼리 종류별로 다른 회차가 되고, 클리닉 회차 출결부엔 클리닉 학생만 있다")
  void lessonAndClinicAreSeparateLessons() {
    String a = createStudent("수업만" + suffix()).get("id");
    String b = createStudent("클리닉도" + suffix()).get("id");
    LocalDate from = LocalDate.now(KST).plusDays(30);
    LocalDate wed = from.with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.WEDNESDAY));
    // a: 수 15:00-16:00 수업 / b: 수 15:00-16:00 수업 + 16:00-16:30 클리닉, a 는 같은 시각을 '클리닉'으로도 갖지 않는다
    assertThat(
            api.post(
                    "/api/v1/academy/students/" + a + "/schedules",
                    owner,
                    apply(from, List.of(slot(3, "15:00", "16:00"))))
                .status())
        .isEqualTo(200);
    Response rb =
        api.post(
            "/api/v1/academy/students/" + b + "/schedules",
            owner,
            apply(from, List.of(slot(3, "15:00", "16:00"), clinic(3, "16:00", "16:30"))));
    assertThat(rb.status()).as(rb.body()).isEqualTo(200);
    assertThat((List<String>) rb.json("$.personal[?(@.startTime == '16:00')].kind"))
        .containsExactly("CLINIC");

    Response lessons = api.get("/api/v1/academy/lessons?date=" + wed, owner);
    List<String> main =
        lessons.json(
            "$[?(@.kind == 'LESSON' && @.startTime == '15:00' && @.endTime == '16:00')].id");
    List<String> clinicIds =
        lessons.json(
            "$[?(@.kind == 'CLINIC' && @.startTime == '16:00' && @.endTime == '16:30')].id");
    assertThat(main).hasSize(1);
    assertThat(clinicIds).hasSize(1);
    assertThat(
            (List<String>) lessons.json("$[?(@.id == '" + clinicIds.getFirst() + "')].className"))
        .containsExactly("클리닉");
    List<String> mainRoster =
        api.get("/api/v1/academy/lessons/" + main.getFirst() + "/attendance", owner)
            .json("$[*].studentId");
    List<String> clinicRoster =
        api.get("/api/v1/academy/lessons/" + clinicIds.getFirst() + "/attendance", owner)
            .json("$[*].studentId");
    assertThat(mainRoster).contains(a, b);
    assertThat(clinicRoster).contains(b).doesNotContain(a);
  }

  @Test
  @DisplayName("대시보드 시간대별 현황: 날짜의 회차와 회차별 학생·출결 상태(미체크 null)를 준다")
  void lessonBoardShowsStudentsAndStatus() {
    String a = createStudent("보드출석" + suffix()).get("id");
    String b = createStudent("보드미체크" + suffix()).get("id");
    LocalDate from = LocalDate.now(KST).plusDays(40);
    LocalDate fri = from.with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.FRIDAY));
    for (String id : List.of(a, b)) {
      assertThat(
              api.post(
                      "/api/v1/academy/students/" + id + "/schedules",
                      owner,
                      apply(from, List.of(slot(5, "13:00", "14:00"), clinic(5, "14:00", "14:30"))))
                  .status())
          .isEqualTo(200);
    }
    Response board = api.get("/api/v1/academy/lessons/board?date=" + fri, owner);
    assertThat(board.status()).as(board.body()).isEqualTo(200);
    String main =
        ((List<String>)
                board.json(
                    "$.lessons[?(@.lesson.kind == 'LESSON' && @.lesson.startTime == '13:00')].lesson.id"))
            .getFirst();
    Response saved =
        api.put(
            "/api/v1/academy/lessons/" + main + "/attendance",
            owner,
            Map.of("records", List.of(Map.of("studentId", a, "status", "LATE", "memo", ""))));
    assertThat(saved.status()).as(saved.body()).isLessThan(300);

    board = api.get("/api/v1/academy/lessons/board?date=" + fri, owner);
    String l = "$.lessons[?(@.lesson.id == '" + main + "')]";
    assertThat((List<String>) board.json(l + ".students[?(@.studentId == '" + a + "')].status"))
        .containsExactly("LATE");
    assertThat((List<Object>) board.json(l + ".students[?(@.studentId == '" + b + "')].status"))
        .containsExactly((Object) null);
    assertThat(
            (List<String>)
                board.json(
                    "$.lessons[?(@.lesson.kind == 'CLINIC' && @.lesson.startTime == '14:00')].students[*].studentId"))
        .contains(a, b);
    assertThat((String) board.json("$.date")).isEqualTo(fri.toString());
    assertThat(api.get("/api/v1/academy/lessons/board", owner).status()).isEqualTo(400);
  }

  private Map<String, String> createStudent(String name) {
    Response r =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중1",
                "guardian",
                Map.of(
                    "name",
                    name + " 어머니",
                    "phone",
                    "010-0000-" + (1000 + (int) (Math.random() * 8999)))));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return Map.of("id", r.json("$.id"), "no", r.json("$.studentNo"));
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 6);
  }
}
