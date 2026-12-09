package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학년별 진도표(엑셀 가져오기 병합) · 학생별 진도 · 단원평가 · 학원 일정 · 운영 콘솔 학원 개설. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ProgressPlanIT extends IntegrationTestSupport {

  private static final String P = "/api/v1/academy/progress";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;
  private String subjectId;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    subjectId = api.get("/api/v1/academy/curriculum", owner).json("$[0].subjectId");
  }

  private static Map<String, Object> lesson(String section, String content) {
    Map<String, Object> m = new HashMap<>();
    m.put("section", section);
    m.put("content", content);
    return m;
  }

  private Response importPlan(List<Map<String, Object>> units, boolean removeMissing) {
    return importPlan("초3", 2, units, removeMissing);
  }

  private Response importPlan(
      String grade, int semester, List<Map<String, Object>> units, boolean removeMissing) {
    return api.put(
        P + "/plan",
        owner,
        Map.of(
            "subjectId",
            subjectId,
            "grade",
            grade,
            "semester",
            semester,
            "courseName",
            grade + "-" + semester,
            "removeMissing",
            removeMissing,
            "units",
            units));
  }

  @Test
  @DisplayName("엑셀 진도표를 가져오고, 다시 가져와도 같은 항목·학생 진도 기록은 유지된다")
  void importMergeKeepsProgress() {
    List<Map<String, Object>> units =
        List.of(
            Map.of(
                "title",
                "1. 곱셈",
                "lessons",
                List.of(
                    lesson(null, "01 (세 자리수) × (한 자리수)"),
                    lesson(null, "교과서 익힘책 유형"),
                    lesson(null, "02 (몇십) × (몇십)"),
                    lesson(null, "교과서 익힘책 유형"),
                    lesson(null, "단원테스트"))),
            Map.of("title", "2. 나눗셈", "lessons", List.of(lesson(null, "01 (몇십) ÷ (몇)"))));
    Response first = importPlan(units, false);
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    assertThat((Integer) first.json("$.lessonsCreated")).isEqualTo(6);

    Response plan = api.get(P + "/plan?subjectId=" + subjectId + "&grade=초3&semester=2", owner);
    assertThat(plan.status()).as(plan.body()).isEqualTo(200);
    assertThat((String) plan.json("$.courseName")).isEqualTo("초3-2");
    assertThat((List<String>) plan.json("$.units[0].lessons[*].kind"))
        .containsExactly("CONCEPT", "PRACTICE", "CONCEPT", "PRACTICE", "TEST");
    List<String> lessonIds = plan.json("$.units[0].lessons[*].id");

    String studentId = api.get("/api/v1/academy/students", owner).json("$[0].id");
    Response mark =
        api.put(
            P + "/students/" + studentId + "/lessons",
            owner,
            Map.of("lessonIds", lessonIds.subList(0, 2), "done", true, "doneOn", "2026-03-10"));
    assertThat(mark.status()).as(mark.body()).isEqualTo(204);

    // 중간에 줄 하나를 더하고, '2. 나눗셈'은 빠진 채로 다시 가져온다 (removeMissing=false → 대단원 유지)
    List<Map<String, Object>> again =
        List.of(
            Map.of(
                "title",
                "1. 곱셈",
                "lessons",
                List.of(
                    lesson(null, "01 (세 자리수) × (한 자리수)"),
                    lesson(null, "교과서 익힘책 유형"),
                    lesson(null, "02 (몇십) × (몇십)"),
                    lesson(null, "교과서 익힘책 유형"),
                    lesson(null, "단원마무리"),
                    lesson(null, "단원테스트"))));
    Response second = importPlan(again, false);
    assertThat(second.status()).as(second.body()).isEqualTo(200);
    assertThat((Integer) second.json("$.lessonsCreated")).isEqualTo(1);
    assertThat((Integer) second.json("$.lessonsKept")).isEqualTo(5);
    assertThat((Integer) second.json("$.unitsRemoved")).isZero();

    Response progress = api.get(P + "/students/" + studentId + "?subjectId=" + subjectId, owner);
    assertThat((List<String>) progress.json("$.done[*].lessonId"))
        .containsExactlyInAnyOrderElementsOf(lessonIds.subList(0, 2));

    Response overview = api.get(P + "/overview?subjectId=" + subjectId, owner);
    assertThat((List<Integer>) overview.json("$[?(@.studentId == '" + studentId + "')].done"))
        .containsExactly(2);
    assertThat((List<Integer>) overview.json("$[?(@.studentId == '" + studentId + "')].total"))
        .containsExactly(7);

    // removeMissing=true 이면 엑셀에 없는 대단원을 지운다
    Response third = importPlan(again, true);
    assertThat((Integer) third.json("$.unitsRemoved")).isEqualTo(1);
  }

  @Test
  @DisplayName("단원평가: 점수·재시를 저장하고 성적표에 나오며, 비우면 지워진다. 성취도·특이사항도 저장한다")
  void unitScores() {
    importPlan(
        "초4",
        1,
        List.of(Map.of("title", "3. 원", "lessons", List.of(lesson("01 원", "원의 중심")))),
        false);
    Response sheet = api.get(P + "/scores?subjectId=" + subjectId + "&grade=초4", owner);
    assertThat(sheet.status()).as(sheet.body()).isEqualTo(200);
    String unitId = ((List<String>) sheet.json("$.units[?(@.title == '3. 원')].id")).getFirst();
    String studentId = api.get("/api/v1/academy/students", owner).json("$[0].id");

    Map<String, Object> retest = new HashMap<>();
    retest.put("studentId", studentId);
    retest.put("unitId", unitId);
    retest.put("score", null);
    retest.put("retest", true);
    assertThat(api.put(P + "/scores", owner, List.of(retest)).status()).isEqualTo(204);
    Response notes =
        api.put(
            P + "/notes",
            owner,
            Map.of(
                "subjectId",
                subjectId,
                "grade",
                "초4",
                "notes",
                List.of(Map.of("studentId", studentId, "achievement", "A", "note", "3단원 재시"))));
    assertThat(notes.status()).as(notes.body()).isEqualTo(204);

    Response after = api.get(P + "/scores?subjectId=" + subjectId + "&grade=초4", owner);
    assertThat((List<Boolean>) after.json("$.scores[?(@.unitId == '" + unitId + "')].retest"))
        .containsExactly(true);
    assertThat((List<String>) after.json("$.students[*].id")).contains(studentId);
    assertThat((List<String>) after.json("$.notes[*].achievement")).contains("A");

    retest.put("retest", false);
    assertThat(api.put(P + "/scores", owner, List.of(retest)).status()).isEqualTo(204);
    Response cleared = api.get(P + "/scores?subjectId=" + subjectId + "&grade=초4", owner);
    assertThat((List<Object>) cleared.json("$.scores[?(@.unitId == '" + unitId + "')]")).isEmpty();

    Map<String, Object> bad = new HashMap<>(retest);
    bad.put("score", 120);
    assertThat(api.put(P + "/scores", owner, List.of(bad)).status()).isEqualTo(400);
  }

  @Test
  @DisplayName("학원 일정: 등록·기간 조회, 일괄 등록은 같은 날·같은 이름을 건너뛴다")
  void academyEvents() {
    String ev = "/api/v1/academy/events";
    Response created =
        api.post(
            ev,
            owner,
            Map.of(
                "startsOn",
                "2026-07-07",
                "endsOn",
                "2026-07-09",
                "title",
                "기말고사",
                "category",
                "EXAM"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    Response bulk =
        api.post(
            ev + "/bulk",
            owner,
            Map.of(
                "skipDuplicates",
                true,
                "events",
                List.of(
                    Map.of("startsOn", "2026-07-07", "title", "기말고사"),
                    Map.of("startsOn", "2026-07-28", "title", "Math+DAY"))));
    assertThat(bulk.status()).as(bulk.body()).isEqualTo(200);
    assertThat((Integer) bulk.json("$.created")).isEqualTo(1);
    assertThat((Integer) bulk.json("$.skipped")).isEqualTo(1);

    Response list = api.get(ev + "?from=2026-07-08&to=2026-07-31", owner);
    assertThat((List<String>) list.json("$[*].title")).contains("기말고사", "Math+DAY");
    Response bad =
        api.post(
            ev, owner, Map.of("startsOn", "2026-07-09", "endsOn", "2026-07-01", "title", "거꾸로"));
    assertThat(bad.status()).isEqualTo(400);
  }

  @Test
  @DisplayName("운영 콘솔: 학원을 직접 개설하면 원장이 바로 로그인하고, 같은 아이디는 거부된다")
  void platformCreatesAcademy() {
    String admin = api.loginToPlatform("admin", "test-admin-1234");
    Map<String, Object> body =
        Map.of(
            "loginId",
            "progress-it-owner",
            "password",
            "abcd1234!",
            "ownerName",
            "원장",
            "academy",
            Map.of("name", "진도 테스트 학원"));
    Response created = api.post("/api/v1/platform/academies", admin, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat(api.loginToTenant("progress-it-owner", "abcd1234!")).isNotBlank();
    assertThat(api.post("/api/v1/platform/academies", admin, body).status()).isEqualTo(409);
    // 학원 계정은 운영 콘솔 API를 쓸 수 없다
    assertThat(api.post("/api/v1/platform/academies", owner, body).status()).isEqualTo(403);
  }
}
