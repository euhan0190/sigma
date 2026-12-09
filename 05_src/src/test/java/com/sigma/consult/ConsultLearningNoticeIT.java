package com.sigma.consult;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 상담·입학, 과제·시험, 공지사항 — 미리보기 화면 실제 연결 3~5단계. */
class ConsultLearningNoticeIT extends IntegrationTestSupport {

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
  @DisplayName("상담 문의 등록(연락처 가림) → 단계 이동 → 상담 기록 → 이탈 사유")
  void leads() {
    var created =
        api.post(
            "/api/v1/academy/leads",
            owner,
            Map.of(
                "studentName", "상담" + suffix,
                "guardianName", "보호자",
                "phone", "010-0000-" + suffix,
                "grade", "중2",
                "interest", "수학",
                "source", "블로그",
                "scheduledAt", Instant.now().plus(1, ChronoUnit.DAYS).toString(),
                "memo", "레벨 테스트 희망"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = JsonPath.parse(created.body()).read("$", String.class);

    List<Map<String, Object>> mine =
        JsonPath.read(api.get("/api/v1/academy/leads", owner).body(), "$[?(@.id == '" + id + "')]");
    assertThat(mine.getFirst().get("status")).isEqualTo("SCHEDULED");
    assertThat((String) mine.getFirst().get("phone"))
        .contains("****")
        .doesNotContain("0000-" + suffix);
    assertThat(mine.getFirst().get("memo")).isEqualTo("레벨 테스트 희망");
    assertThat(mine.getFirst().get("assignee")).isEqualTo("김지훈");

    var note =
        api.post(
            "/api/v1/academy/leads/" + id + "/notes",
            owner,
            Map.of("channel", "VISIT", "content", "방문 상담, 중2 심화반 추천"));
    assertThat(note.status()).as(note.body()).isEqualTo(201);
    assertThat(
            (List<?>)
                JsonPath.read(api.get("/api/v1/academy/leads/" + id + "/notes", owner).body(), "$"))
        .hasSize(1);
    List<Map<String, Object>> consulted =
        JsonPath.read(api.get("/api/v1/academy/leads", owner).body(), "$[?(@.id == '" + id + "')]");
    assertThat(consulted.getFirst().get("status")).isEqualTo("CONSULTED");

    var lost =
        api.put(
            "/api/v1/academy/leads/" + id + "/status",
            owner,
            Map.of("status", "LOST", "lostReason", "통학 거리"));
    assertThat(lost.status()).as(lost.body()).isEqualTo(200);
  }

  @Test
  @DisplayName("과제 등록 → 수강생마다 미제출 행 → 제출 체크, 시험 등록 → 점수 입력 → 평균·석차, 만점 초과 거부")
  void assignmentsAndExams() {
    List<Map<String, Object>> classes =
        JsonPath.read(
            api.get("/api/v1/academy/class-groups", owner).body(), "$[?(@.enrolled > 1)]");
    String classId = (String) classes.getFirst().get("id");
    int enrolled = (Integer) classes.getFirst().get("enrolled");

    var a =
        api.post(
            "/api/v1/academy/assignments",
            owner,
            Map.of(
                "classGroupId",
                classId,
                "title",
                "과제" + suffix,
                "dueAt",
                Instant.now().plus(3, ChronoUnit.DAYS).toString()));
    assertThat(a.status()).as(a.body()).isEqualTo(201);
    String assignmentId = JsonPath.parse(a.body()).read("$", String.class);
    var subs = api.get("/api/v1/academy/assignments/" + assignmentId + "/submissions", owner);
    List<String> students = JsonPath.read(subs.body(), "$[*].studentId");
    assertThat(students).hasSize(enrolled);
    api.put(
        "/api/v1/academy/assignments/" + assignmentId + "/submissions",
        owner,
        List.of(Map.of("studentId", students.getFirst(), "status", "SUBMITTED")));
    List<Map<String, Object>> row =
        JsonPath.read(
            api.get("/api/v1/academy/assignments", owner).body(),
            "$[?(@.id == '" + assignmentId + "')]");
    assertThat(row.getFirst().get("submitted")).isEqualTo(1);
    assertThat(row.getFirst().get("total")).isEqualTo(enrolled);

    var e =
        api.post(
            "/api/v1/academy/exams",
            owner,
            Map.of(
                "classGroupId",
                classId,
                "name",
                "시험" + suffix,
                "date",
                LocalDate.now().toString()));
    assertThat(e.status()).as(e.body()).isEqualTo(201);
    String examId = JsonPath.parse(e.body()).read("$", String.class);
    Map<String, Object> missing = new HashMap<>();
    missing.put("studentId", students.get(1));
    missing.put("score", 70);
    var scores =
        api.put(
            "/api/v1/academy/exams/" + examId + "/scores",
            owner,
            List.of(Map.of("studentId", students.getFirst(), "score", 90), missing));
    assertThat(scores.status()).as(scores.body()).isEqualTo(200);
    List<Map<String, Object>> exam =
        JsonPath.read(
            api.get("/api/v1/academy/exams", owner).body(), "$[?(@.id == '" + examId + "')]");
    assertThat(((Number) exam.getFirst().get("average")).doubleValue()).isEqualTo(80.0);
    assertThat(exam.getFirst().get("taken")).isEqualTo(2);
    List<Map<String, Object>> rows = JsonPath.read(exam.getFirst(), "$.rows");
    assertThat(rows.getFirst().get("rank")).isEqualTo(1);
    assertThat(((Number) rows.getFirst().get("score")).doubleValue()).isEqualTo(90.0);

    var over =
        api.put(
            "/api/v1/academy/exams/" + examId + "/scores",
            owner,
            List.of(Map.of("studentId", students.getFirst(), "score", 120)));
    assertThat(over.status()).isEqualTo(400);
  }

  @Test
  @DisplayName("공지 등록(반 대상) → 목록에 반 이름 → 수정 → 삭제, 반 없이 반 대상은 거부")
  void notices() {
    String classId =
        JsonPath.read(api.get("/api/v1/academy/class-groups", owner).body(), "$[0].id");
    var bad =
        api.post(
            "/api/v1/academy/notices",
            owner,
            Map.of(
                "title",
                "x",
                "content",
                "y",
                "target",
                "CLASS",
                "classGroupIds",
                List.of(),
                "pinned",
                false));
    assertThat(bad.status()).isEqualTo(400);

    var created =
        api.post(
            "/api/v1/academy/notices",
            owner,
            Map.of(
                "title",
                "공지" + suffix,
                "content",
                "내용",
                "target",
                "CLASS",
                "classGroupIds",
                List.of(classId),
                "pinned",
                true));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = JsonPath.parse(created.body()).read("$", String.class);
    List<Map<String, Object>> row =
        JsonPath.read(
            api.get("/api/v1/academy/notices", owner).body(), "$[?(@.id == '" + id + "')]");
    assertThat((List<?>) row.getFirst().get("classNames")).hasSize(1);
    assertThat(row.getFirst().get("pinned")).isEqualTo(true);

    var update =
        api.put(
            "/api/v1/academy/notices/" + id,
            owner,
            Map.of("title", "공지수정" + suffix, "content", "내용2", "target", "ALL", "pinned", false));
    assertThat(update.status()).as(update.body()).isEqualTo(200);
    assertThat(api.get("/api/v1/academy/notices", owner).body()).contains("공지수정" + suffix);
    assertThat(api.delete("/api/v1/academy/notices/" + id, owner).status()).isEqualTo(204);
  }
}
