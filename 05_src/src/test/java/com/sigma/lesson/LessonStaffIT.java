package com.sigma.lesson;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 직원·권한, 과목·강의실, 반·시간표, 회차 출결, 출결 통계 — 미리보기 화면 실제 연결 1단계. */
class LessonStaffIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;
  private final String suffix = String.format("%04d", System.nanoTime() % 10000);

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("직원 등록 → 임시 비밀번호로 로그인 → 중지하면 학원에 들어갈 수 없다, 권한 표 변경")
  void staffAndRoles() {
    var created =
        api.post(
            "/api/v1/academy/staff",
            owner,
            Map.of(
                "name", "정강사" + suffix,
                "roleCode", "TEACHER",
                "loginId", "t" + suffix + "x",
                "phone", "010-0000-" + suffix,
                "subject", "수학",
                "address", "서울시 강남구 대치동 1-2",
                "memo", "주 3회 근무"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String temp = created.json("$.temporaryPassword");
    assertThat(temp).hasSize(11);

    var list = api.get("/api/v1/academy/staff", owner);
    List<Map<String, Object>> me =
        JsonPath.read(list.body(), "$[?(@.loginId == 't" + suffix + "x')]");
    assertThat(me).hasSize(1);
    assertThat(me.getFirst().get("roleCode")).isEqualTo("TEACHER");
    assertThat((String) me.getFirst().get("phone")).contains("****");
    // 주소·비고: 원장에게는 보이고, 주소는 암호화해 저장한다
    assertThat(me.getFirst().get("address")).isEqualTo("서울시 강남구 대치동 1-2");
    assertThat(me.getFirst().get("memo")).isEqualTo("주 3회 근무");
    byte[] stored =
        platformDb
            .jdbc()
            .sql("select address_enc from tenant_member where id = ?::uuid")
            .param(created.<String>json("$.id"))
            .query(byte[].class)
            .single();
    assertThat(new String(stored, java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("대치동");
    assertThat(list.body()).doesNotContain("password");

    String teacher = api.loginToTenant("t" + suffix + "x", temp);
    // 강사는 직원 등록 권한이 없다
    var denied =
        api.post(
            "/api/v1/academy/staff",
            teacher,
            Map.of("name", "x", "roleCode", "STAFF", "loginId", "nope" + suffix));
    assertThat(denied.status()).isEqualTo(403);

    // 같은 아이디는 쓸 수 없다
    var dup =
        api.post(
            "/api/v1/academy/staff",
            owner,
            Map.of("name", "중복", "roleCode", "STAFF", "loginId", "t" + suffix + "x"));
    assertThat(dup.status()).isEqualTo(409);

    // 권한 표: 강사에게 반 관리(CLASS_WRITE) 주기 → 바로 반영
    var grant =
        api.put(
            "/api/v1/academy/roles/TEACHER/permissions/CLASS_WRITE",
            owner,
            Map.of("granted", true));
    assertThat(grant.status()).as(grant.body()).isEqualTo(200);
    List<String> teacherPerms =
        JsonPath.read(api.get("/api/v1/academy/roles", owner).body(), "$.permissions.TEACHER");
    assertThat(teacherPerms).contains("CLASS_WRITE");
    api.put(
        "/api/v1/academy/roles/TEACHER/permissions/CLASS_WRITE", owner, Map.of("granted", false));
    var ownerRole =
        api.put(
            "/api/v1/academy/roles/OWNER/permissions/CLASS_WRITE", owner, Map.of("granted", false));
    assertThat(ownerRole.status()).isEqualTo(409);

    // 중지
    String memberId = (String) me.getFirst().get("id");
    var disable =
        api.put(
            "/api/v1/academy/staff/" + memberId + "/status", owner, Map.of("status", "DISABLED"));
    assertThat(disable.status()).as(disable.body()).isEqualTo(200);
    assertThat(api.get("/api/v1/academy/staff", teacher).status()).isIn(401, 403);

    // 원장 본인 정보 수정: 역할은 보내지 않는다(바꿀 수 없음). OWNER를 보내면 형식 오류
    Map<String, Object> ownerRow =
        JsonPath.<List<Map<String, Object>>>read(list.body(), "$[?(@.loginId == 'owner')]")
            .getFirst();
    String ownerPath = "/api/v1/academy/staff/" + ownerRow.get("id");
    Map<String, Object> self = new java.util.HashMap<>();
    self.put("name", ownerRow.get("name"));
    self.put("email", ownerRow.get("email"));
    var selfEdit = api.put(ownerPath, owner, self);
    assertThat(selfEdit.status()).as(selfEdit.body()).isIn(200, 204);
    self.put("roleCode", "OWNER");
    assertThat(api.put(ownerPath, owner, self).status()).isEqualTo(400);
  }

  @Test
  @DisplayName("과목·강의실 등록 → 반 만들기 → 이번 주 회차 자동 생성(충돌 표시) → 출결 저장 → 출결부·통계 반영")
  void classesLessonsAttendance() {
    String subjectId =
        api.post("/api/v1/academy/subjects", owner, Map.of("name", "코딩" + suffix)).json("$.id");
    String roomId =
        api.post("/api/v1/academy/classrooms", owner, Map.of("name", "R" + suffix, "capacity", 8))
            .json("$.id");
    var setup = api.get("/api/v1/academy/lesson-setup", owner);
    assertThat(setup.body()).contains("코딩" + suffix).contains("R" + suffix);
    String teacherId = JsonPath.read(setup.body(), "$.teachers[0].id");

    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    int dow = today.getDayOfWeek().getValue();
    var create =
        api.post(
            "/api/v1/academy/class-groups",
            owner,
            Map.of(
                "name",
                "코딩반" + suffix,
                "subjectId",
                subjectId,
                "grade",
                "중1",
                "teacherId",
                teacherId,
                "capacity",
                8,
                "tuition",
                150000,
                "schedule",
                List.of(
                    Map.of(
                        "dayOfWeek",
                        dow,
                        "startTime",
                        "23:00",
                        "endTime",
                        "23:50",
                        "classroomId",
                        roomId))));
    assertThat(create.status()).as(create.body()).isEqualTo(201);
    String classId = JsonPath.parse(create.body()).read("$", String.class);

    var classes = api.get("/api/v1/academy/class-groups", owner);
    List<Map<String, Object>> mine =
        JsonPath.read(classes.body(), "$[?(@.id == '" + classId + "')]");
    assertThat(mine.getFirst().get("scheduleText")).asString().endsWith("23:00-23:50");
    assertThat(mine.getFirst().get("subject")).isEqualTo("코딩" + suffix);

    // 오늘 회차가 시간표로 생긴다
    var lessons = api.get("/api/v1/academy/lessons?date=" + today, owner);
    assertThat(lessons.status()).as(lessons.body()).isEqualTo(200);
    List<Map<String, Object>> todays =
        JsonPath.read(lessons.body(), "$[?(@.classGroupId == '" + classId + "')]");
    assertThat(todays).hasSize(1);
    assertThat(todays.getFirst().get("startTime")).isEqualTo("23:00");
    String lessonId = (String) todays.getFirst().get("id");
    // 다시 조회해도 회차가 두 번 생기지 않는다
    LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    List<Map<String, Object>> week =
        JsonPath.read(
            api.get("/api/v1/academy/lessons?from=" + monday + "&to=" + monday.plusDays(6), owner)
                .body(),
            "$[?(@.classGroupId == '" + classId + "')]");
    assertThat(week).hasSize(1);

    // 수강생 1명 배정(학생 등록 시 반 선택) → 출결부에 나온다
    var student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                "출결" + suffix,
                "grade",
                "중1",
                "guardian",
                Map.of("name", "보호자", "phone", "010-0000-" + suffix),
                "tuitions",
                List.of(Map.of("classGroupId", classId))));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    String studentId = student.json("$.id");
    var sheet = api.get("/api/v1/academy/lessons/" + lessonId + "/attendance", owner);
    assertThat(sheet.status()).as(sheet.body()).isEqualTo(200);
    assertThat((List<?>) JsonPath.read(sheet.body(), "$[?(@.studentId == '" + studentId + "')]"))
        .hasSize(1);

    var save =
        api.put(
            "/api/v1/academy/lessons/" + lessonId + "/attendance",
            owner,
            Map.of(
                "records",
                List.of(Map.of("studentId", studentId, "status", "LATE", "memo", "버스 지연"))));
    assertThat(save.status()).as(save.body()).isEqualTo(200);
    List<Map<String, Object>> after =
        JsonPath.read(
            api.get("/api/v1/academy/lessons/" + lessonId + "/attendance", owner).body(),
            "$[?(@.studentId == '" + studentId + "')]");
    assertThat(after.getFirst().get("status")).isEqualTo("LATE");
    assertThat(after.getFirst().get("memo")).isEqualTo("버스 지연");

    var stats = api.get("/api/v1/academy/attendance/stats", owner);
    assertThat(stats.status()).as(stats.body()).isEqualTo(200);
    assertThat((List<?>) JsonPath.read(stats.body(), "$.weeks")).hasSize(8);
    assertThat(((Number) JsonPath.read(stats.body(), "$.breakdown.LATE")).intValue())
        .isGreaterThanOrEqualTo(1);

    // 수강생이 있는 반은 종료할 수 없다
    assertThat(
            api.post("/api/v1/academy/class-groups/" + classId + "/close", owner, Map.of())
                .status())
        .isEqualTo(409);
    // 시간표에서 쓰는 강의실은 지울 수 없다
    assertThat(api.delete("/api/v1/academy/classrooms/" + roomId, owner).status()).isEqualTo(409);
  }

  @Test
  @DisplayName("다른 학원의 반은 보이지 않는다 (RLS)")
  void otherTenantIsolated() {
    var other = testData().academy("다른학원" + suffix);
    testData().classGroup(other, "남의반" + suffix, 100000);
    assertThat(api.get("/api/v1/academy/class-groups", owner).body())
        .doesNotContain("남의반" + suffix);
  }
}
