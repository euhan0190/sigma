package com.sigma.learning;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학습 관리 흐름: 과제·시험을 진도표 단원에 연결하고, 제출·채점 통합 목록에서 과제 제출을 본다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class LearningFlowIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("과제·시험에 단원 연결 → 목록에 단원 이름, 과제 제출은 통합 목록에 상태별로 나온다")
  void unitLinkAndUnifiedSubmissions() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    String unitId = api.get("/api/v1/academy/curriculum", owner).json("$[0].id");
    String unitTitle = api.get("/api/v1/academy/curriculum", owner).json("$[0].title");
    List<Map<String, Object>> classes =
        JsonPath.read(
            api.get("/api/v1/academy/class-groups", owner).body(), "$[?(@.status == 'ACTIVE')]");
    String classId = (String) classes.getFirst().get("id");
    List<String> students =
        api.get("/api/v1/academy/students?q=", owner).json("$[?(@.status == 'ENROLLED')].id");

    // 과제: 학생 2명 + 단원 연결
    String title = "단원 과제 " + System.nanoTime();
    Map<String, Object> body = new HashMap<>();
    body.put("studentIds", List.of(students.get(0), students.get(1)));
    body.put("title", title);
    body.put("dueAt", Instant.now().plus(2, ChronoUnit.DAYS).toString());
    body.put("unitId", unitId);
    var created = api.post("/api/v1/academy/assignments", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String assignmentId = created.json("$");
    List<Map<String, Object>> row =
        api.get("/api/v1/academy/assignments", owner).json("$[?(@.id == '" + assignmentId + "')]");
    assertThat(row.getFirst())
        .containsEntry("unitId", unitId)
        .containsEntry("unitTitle", unitTitle);

    // 없는 단원은 거부
    body.put("unitId", "00000000-0000-7000-8000-000000000000");
    assertThat(api.post("/api/v1/academy/assignments", owner, body).status()).isEqualTo(404);

    // 통합 목록: 처음엔 미제출(SENT) → 제출 체크하면 SUBMITTED → 완료하면 GRADED
    String q = "$[?(@.kind == 'HOMEWORK' && @.id == '" + assignmentId + "')]";
    List<Map<String, Object>> sent = api.get("/api/v1/academy/learning-submissions", owner).json(q);
    assertThat(sent).hasSize(2).allSatisfy(r -> assertThat(r).containsEntry("status", "SENT"));
    assertThat(
            api.put(
                    "/api/v1/academy/assignments/" + assignmentId + "/submissions",
                    owner,
                    List.of(Map.of("studentId", students.get(0), "status", "SUBMITTED")))
                .status())
        .isEqualTo(200);
    List<Map<String, Object>> waiting =
        api.get("/api/v1/academy/learning-submissions?status=SUBMITTED", owner).json(q);
    assertThat(waiting).hasSize(1);
    assertThat(waiting.getFirst()).containsEntry("studentId", students.get(0));
    api.put(
        "/api/v1/academy/assignments/" + assignmentId + "/submissions",
        owner,
        List.of(Map.of("studentId", students.get(0), "status", "COMPLETED", "feedback", "잘했어요")));
    List<Map<String, Object>> graded =
        api.get("/api/v1/academy/learning-submissions?status=GRADED", owner).json(q);
    assertThat(graded.getFirst())
        .containsEntry("rawStatus", "COMPLETED")
        .containsEntry("feedback", "잘했어요");
    assertThat(api.get("/api/v1/academy/learning-submissions?status=BAD", owner).status())
        .isEqualTo(400);

    // 시험: 단원 연결
    Map<String, Object> exam = new HashMap<>();
    exam.put("classGroupId", classId);
    exam.put("name", "단원평가 " + System.nanoTime());
    exam.put("date", LocalDate.now().toString());
    exam.put("unitId", unitId);
    var examCreated = api.post("/api/v1/academy/exams", owner, exam);
    assertThat(examCreated.status()).as(examCreated.body()).isEqualTo(201);
    String examId = examCreated.json("$");
    List<Map<String, Object>> examRow =
        api.get("/api/v1/academy/exams", owner).json("$[?(@.id == '" + examId + "')]");
    assertThat(examRow.getFirst()).containsEntry("unitTitle", unitTitle);
  }
}
