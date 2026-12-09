package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 오늘 학습 기록(문제집·진행 상태) → 진도 상태 반영 → 학생 학습 리포트, 그리고 학생 번호 직접 입력. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudyIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  private static Map<String, Object> entry(String lessonId, String workbookId, String status) {
    Map<String, Object> m = new HashMap<>();
    m.put("lessonId", lessonId);
    m.put("workbookId", workbookId);
    m.put("status", status);
    return m;
  }

  @Test
  @DisplayName("오늘 학습: 항목·문제집·진행 상태를 저장하면 진도 상태와 리포트에 반영되고, 빼면 지워진다")
  void studyDayAndReport() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    String subjectId = api.get("/api/v1/academy/curriculum", owner).json("$[0].subjectId");
    Response imported =
        api.put(
            "/api/v1/academy/progress/plan",
            owner,
            Map.of(
                "subjectId",
                subjectId,
                "grade",
                "중3",
                "semester",
                1,
                "removeMissing",
                false,
                "units",
                List.of(
                    Map.of(
                        "title",
                        "1. 제곱근과 실수",
                        "lessons",
                        List.of(Map.of("content", "01 제곱근"), Map.of("content", "02 무리수"))))));
    assertThat(imported.status()).as(imported.body()).isEqualTo(200);
    List<String> lessons =
        api.get(
                "/api/v1/academy/progress/plan?subjectId=" + subjectId + "&grade=중3&semester=1",
                owner)
            .json("$.units[0].lessons[*].id");

    Response wb = api.post("/api/v1/academy/study/workbooks", owner, Map.of("name", "쎈수학-IT"));
    assertThat(wb.status()).as(wb.body()).isEqualTo(201);
    String workbookId = wb.body().replace("\"", "");
    assertThat(
            api.post("/api/v1/academy/study/workbooks", owner, Map.of("name", "쎈수학-IT")).status())
        .isEqualTo(409);

    String studentId = api.get("/api/v1/academy/students", owner).json("$[0].id");
    String today = LocalDate.now().toString();
    String day = "/api/v1/academy/study/students/" + studentId + "/day";
    Response saved =
        api.put(
            day,
            owner,
            Map.of(
                "studiedOn",
                today,
                "entries",
                List.of(
                    entry(lessons.get(0), workbookId, "DONE"),
                    entry(lessons.get(1), workbookId, "IN_PROGRESS"))));
    assertThat(saved.status()).as(saved.body()).isEqualTo(204);
    assertThat((List<String>) api.get(day + "?date=" + today, owner).json("$[*].status"))
        .containsExactlyInAnyOrder("DONE", "IN_PROGRESS");

    Response progress =
        api.get(
            "/api/v1/academy/progress/students/" + studentId + "?subjectId=" + subjectId, owner);
    assertThat(
            (List<String>)
                progress.json("$.done[?(@.lessonId == '" + lessons.get(1) + "')].status"))
        .containsExactly("IN_PROGRESS");

    Response report =
        api.get(
            "/api/v1/academy/study/report?studentId="
                + studentId
                + "&subjectId="
                + subjectId
                + "&from="
                + today
                + "&to="
                + today,
            owner);
    assertThat(report.status()).as(report.body()).isEqualTo(200);
    assertThat((Integer) report.json("$.summary.studyDays")).isEqualTo(1);
    assertThat((Integer) report.json("$.summary.doneInPeriod")).isEqualTo(1);
    assertThat((List<String>) report.json("$.workbooks[*].name")).contains("쎈수학-IT");
    assertThat((List<Integer>) report.json("$.plans[?(@.grade == '중3')].inProgress"))
        .containsExactly(1);

    // 그 날 기록에서 빼면 기록·진도 상태가 지워진다
    assertThat(
            api.put(
                    day,
                    owner,
                    Map.of(
                        "studiedOn",
                        today,
                        "entries",
                        List.of(entry(lessons.get(0), workbookId, "DONE"))))
                .status())
        .isEqualTo(204);
    Response after =
        api.get(
            "/api/v1/academy/progress/students/" + studentId + "?subjectId=" + subjectId, owner);
    assertThat((List<?>) after.json("$.done[?(@.lessonId == '" + lessons.get(1) + "')]")).isEmpty();

    // 기록에 쓰인 문제집은 지우지 않고 숨긴다
    assertThat(api.delete("/api/v1/academy/study/workbooks/" + workbookId, owner).status())
        .isEqualTo(204);
    assertThat(
            (List<Boolean>)
                api.get("/api/v1/academy/study/workbooks", owner)
                    .json("$[?(@.id == '" + workbookId + "')].active"))
        .containsExactly(false);
  }

  @Test
  @DisplayName("학생 번호: 등록할 때 직접 입력하고, 중복이면 거부한다")
  void manualStudentNo() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    Response check = api.get("/api/v1/academy/students/student-no-check?no=777", owner);
    assertThat(check.status()).as(check.body()).isEqualTo(200);
    assertThat((Boolean) check.json("$.available")).isTrue();

    Map<String, Object> body =
        Map.of(
            "name",
            "번호학생",
            "studentNo",
            "777",
            "guardian",
            Map.of("name", "보호자", "phone", "010-7777-0777"));
    Response created = api.post("/api/v1/academy/students", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat((String) created.json("$.studentNo")).isEqualTo("777");

    assertThat(
            (Boolean)
                api.get("/api/v1/academy/students/student-no-check?no=0777", owner)
                    .json("$.available"))
        .isFalse();
    Map<String, Object> dup =
        Map.of(
            "name",
            "번호학생2",
            "studentNo",
            "777",
            "guardian",
            Map.of("name", "보호자2", "phone", "010-7777-0778"));
    assertThat(api.post("/api/v1/academy/students", owner, dup).status()).isEqualTo(409);
    Map<String, Object> bad = new HashMap<>(dup);
    bad.put("studentNo", "A-1");
    assertThat(api.post("/api/v1/academy/students", owner, bad).status()).isEqualTo(400);
  }

  @Test
  @DisplayName("출결 등록 앱: 학생 번호로 학년 진도표·전 기록을 받고, 오늘 학습을 저장한다")
  void kioskStudy() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    String subjectId = api.get("/api/v1/academy/curriculum", owner).json("$[0].subjectId");
    Response student = api.get("/api/v1/academy/students", owner);
    String studentNo = student.json("$[0].studentNo");
    String grade = "고2"; // 학생 학년과 다른 진도표도 고를 수 있다
    api.put(
        "/api/v1/academy/progress/plan",
        owner,
        Map.of(
            "subjectId",
            subjectId,
            "grade",
            grade,
            "semester",
            2,
            "removeMissing",
            false,
            "units",
            List.of(
                Map.of(
                    "title",
                    "키오스크 단원",
                    "lessons",
                    List.of(Map.of("content", "키오스크 01"), Map.of("content", "키오스크 02"))))));

    Response view =
        api.get(
            "/api/v1/academy/study/kiosk?studentNo="
                + studentNo
                + "&grade="
                + grade
                + "&semester=2",
            owner);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((String) view.json("$.grade")).isEqualTo(grade);
    List<String> lessonIds = view.json("$.units[?(@.title == '키오스크 단원')].lessons[*].id");
    assertThat(lessonIds).hasSize(2);

    Response saved =
        api.put(
            "/api/v1/academy/study/kiosk",
            owner,
            Map.of(
                "studentNo", studentNo, "entries", List.of(entry(lessonIds.get(0), null, "DONE"))));
    assertThat(saved.status()).as(saved.body()).isEqualTo(204);

    Response again =
        api.get(
            "/api/v1/academy/study/kiosk?studentNo="
                + studentNo
                + "&grade="
                + grade
                + "&semester=2",
            owner);
    assertThat((List<String>) again.json("$.today[*].lessonId")).containsExactly(lessonIds.get(0));
    assertThat(
            (List<String>)
                again.json("$.progress[?(@.lessonId == '" + lessonIds.get(0) + "')].status"))
        .containsExactly("DONE");
    assertThat(api.get("/api/v1/academy/study/kiosk?studentNo=999999", owner).status())
        .isEqualTo(404);
  }
}
