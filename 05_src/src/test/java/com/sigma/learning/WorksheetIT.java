package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * AI 학습지: 교과과정 → AI 생성(가짜 OpenAI 서버) → 편집 → 보내기 → 학부모 포털 제출(자동 채점) → 선생님 채점, 파일 기반 생성·사진 제출, 월 한도
 * 차단.
 */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class WorksheetIT extends IntegrationTestSupport {

  private static final String LLM = "/api/v1/platform/integrations/llm";
  private static final String WS = "/api/v1/academy/worksheets";
  private static final String STUDENTS = "/api/v1/academy/students";

  /** AI가 돌려주는 학습지 (객관식·단답형·서술형 각 1개) */
  private static final String AI_SHEET =
      """
      ```json
      {"title":"일차방정식 연습","questions":[
        {"type":"MULTIPLE_CHOICE","stem":"2x + 1 = 5 의 해는?","choices":["① 1","② 2","③ 3","④ 4","⑤ 5"],"answer":"2","explanation":"2x=4","level":"EASY","unit":"일차방정식"},
        {"type":"SHORT_ANSWER","stem":"4x = 2 의 해를 구하시오.","choices":null,"answer":"0.5|1/2","explanation":"x=1/2","level":"MEDIUM"},
        {"type":"ESSAY","stem":"등식의 성질을 이용해 3x-6=0 을 푸는 과정을 쓰시오.","choices":null,"answer":"x=2","explanation":"양변에 6을 더하고 3으로 나눈다","level":"HARD"}
      ]}
      ```
      """;

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;
  private String admin;
  private FakeVendorServer fake;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    admin = api.loginToPlatform("admin", "test-admin-1234");
    fake = new FakeVendorServer();
    fake.respond(
        200,
        r -> {
          Map<String, Object> message = Map.of("content", AI_SHEET);
          return com.sigma.learning.WorksheetStore.JSON.writeValueAsString(
              Map.of(
                  "choices",
                  List.of(Map.of("message", message, "finish_reason", "stop")),
                  "usage",
                  Map.of("prompt_tokens", 300, "completion_tokens", 200)));
        });
    Response saved =
        api.put(
            LLM + "/providers/OPENAI",
            admin,
            Map.of("enabled", true, "apiKey", "sk-test-0000", "baseUrl", fake.baseUrl()));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat(api.put(LLM + "/active", admin, Map.of("provider", "OPENAI")).status())
        .isEqualTo(200);
  }

  @AfterEach
  void tearDown() {
    if (fake != null) {
      fake.close();
    }
    platformDb.jdbc().sql("update llm_setting set active_provider = null").update();
    platformDb
        .jdbc()
        .sql("update llm_provider_setting set enabled = false, base_url = null, api_key_enc = null")
        .update();
    platformDb.jdbc().sql("delete from llm_tenant_quota").update();
    while (dispatcher.dispatchDue() > 0) {
      // 초대 문자 큐 비우기
    }
  }

  @Test
  @DisplayName("교과과정: 데모 수학 단원이 들어 있고, 단원을 추가·수정·삭제한다")
  void curriculum() {
    Response list = api.get("/api/v1/academy/curriculum", owner);
    assertThat(list.status()).as(list.body()).isEqualTo(200);
    assertThat((List<String>) list.json("$[?(@.grade == '중1')].title")).contains("일차방정식");
    assertThat((List<String>) list.json("$[*].grade")).contains("초1", "고3");
    String subjectId = list.json("$[0].subjectId");

    Response created =
        api.post(
            "/api/v1/academy/curriculum",
            owner,
            Map.of("subjectId", subjectId, "grade", "중1", "title", "테스트 단원", "description", "설명"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.body().replace("\"", "");
    assertThat(
            api.put(
                    "/api/v1/academy/curriculum/" + id,
                    owner,
                    Map.of("grade", "중2", "title", "바뀐 단원"))
                .status())
        .isEqualTo(204);
    assertThat(
            (List<String>)
                api.get("/api/v1/academy/curriculum?subjectId=" + subjectId, owner)
                    .json("$[?(@.id == '" + id + "')].title"))
        .containsExactly("바뀐 단원");
    assertThat(
            api.post(
                    "/api/v1/academy/curriculum",
                    owner,
                    Map.of("subjectId", subjectId, "grade", "중7", "title", "x"))
                .status())
        .isEqualTo(400);
    assertThat(api.delete("/api/v1/academy/curriculum/" + id, owner).status()).isEqualTo(204);
  }

  @Test
  @DisplayName("단원으로 생성 → 편집 → 보내기 → 포털 제출(객관식·단답형 자동 채점) → 서술형 채점")
  void generateSendSubmitGrade() {
    Response status = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) status.json("$.available")).as(status.body()).isTrue();
    assertThat((String) status.json("$.provider")).isEqualTo("OPENAI");

    Map<String, Object> unit = mathUnit("일차방정식");
    Response generated =
        api.multipart(
            WS + "/generate",
            owner,
            Map.of(
                "mode", List.of("CURRICULUM"),
                "subjectId", List.of((String) unit.get("subjectId")),
                "grade", List.of("중1"),
                "unitIds", List.of((String) unit.get("id")),
                "count", List.of("3"),
                "level", List.of("MIXED"),
                "types", List.of("MULTIPLE_CHOICE", "SHORT_ANSWER", "ESSAY")),
            List.of());
    assertThat(generated.status()).as(generated.body()).isEqualTo(201);
    assertThat((String) generated.json("$.title")).isEqualTo("일차방정식 연습");
    assertThat((List<String>) generated.json("$.questions[*].type"))
        .containsExactly("MULTIPLE_CHOICE", "SHORT_ANSWER", "ESSAY");
    // 보기 번호 머리(①)는 뗀다
    assertThat((String) generated.json("$.questions[0].choices[1]")).isEqualTo("2");
    assertThat((String) generated.json("$.units[0].title")).isEqualTo("일차방정식");
    assertThat(fake.received().getLast().body()).contains("일차방정식").contains("중1");
    String worksheetId = generated.json("$.id");

    // 편집: 객관식 배점 2점
    List<Map<String, Object>> questions = generated.json("$.questions");
    List<Map<String, Object>> edited =
        questions.stream()
            .map(
                q -> {
                  Map<String, Object> m = new HashMap<>(q);
                  if ("MULTIPLE_CHOICE".equals(q.get("type"))) {
                    m.put("points", 2);
                  }
                  return m;
                })
            .toList();
    Response put =
        api.put(WS + "/" + worksheetId, owner, Map.of("title", "1단원 학습지", "questions", edited));
    assertThat(put.status()).as(put.body()).isEqualTo(200);
    assertThat((Integer) put.json("$.questions[0].points")).isEqualTo(2);

    // 학생 2명(서로 다른 집), 첫 학생 보호자는 포털 가입
    String phone = randomPhone();
    String child = createStudent("학습지자녀" + suffix(), phone);
    String other = createStudent("남의집" + suffix(), randomPhone());
    String parent = joinPortal(child, phone);

    Response sent =
        api.post(
            WS + "/" + worksheetId + "/send",
            owner,
            Map.of("studentIds", List.of(child), "answerMode", "TEXT", "dueOn", "2030-01-31"));
    assertThat(sent.status()).as(sent.body()).isEqualTo(200);
    assertThat((Integer) sent.json("$.sent")).isEqualTo(1);
    assertThat(
            (Integer)
                api.post(
                        WS + "/" + worksheetId + "/send",
                        owner,
                        Map.of("studentIds", List.of(child), "answerMode", "TEXT"))
                    .json("$.skipped"))
        .isEqualTo(1);
    assertThat(
            api.put(WS + "/" + worksheetId, owner, Map.of("title", "x", "questions", edited))
                .status())
        .isEqualTo(409);

    // 포털: 목록·상세(제출 전엔 정답 없음)
    String portal = "/api/v1/portal/children/" + child + "/worksheets";
    Response mine = api.get(portal, parent);
    assertThat(mine.status()).as(mine.body()).isEqualTo(200);
    String assignmentId = mine.json("$[0].id");
    assertThat((String) mine.json("$[0].status")).isEqualTo("SENT");
    Response before = api.get(portal + "/" + assignmentId, parent);
    assertThat((Object) before.json("$.questions[0].correctAnswer")).isNull();
    List<String> qids = before.json("$.questions[*].id");

    // 다른 집 자녀 → 404, 직원 미리보기 제출 → 403
    assertThat(api.get("/api/v1/portal/children/" + other + "/worksheets", parent).status())
        .isEqualTo(404);
    assertThat(
            api.multipart(portal + "/" + assignmentId + "/submit", owner, Map.of(), List.of())
                .status())
        .isEqualTo(403);

    String answers =
        WorksheetStore.JSON.writeValueAsString(
            List.of(
                Map.of("questionId", qids.get(0), "answerText", "②"),
                Map.of("questionId", qids.get(1), "answerText", " 1/2 "),
                Map.of("questionId", qids.get(2), "answerText", "양변에 6을 더하면 3x=6, x=2")));
    Response submitted =
        api.multipart(
            portal + "/" + assignmentId + "/submit",
            parent,
            Map.of("answers", List.of(answers)),
            List.of());
    assertThat(submitted.status()).as(submitted.body()).isEqualTo(200);
    assertThat((String) submitted.json("$.status")).isEqualTo("SUBMITTED");
    assertThat((Boolean) submitted.json("$.questions[0].isCorrect")).isTrue();
    assertThat((Boolean) submitted.json("$.questions[1].isCorrect")).isTrue();
    assertThat((Object) submitted.json("$.questions[2].isCorrect")).isNull();
    assertThat((String) submitted.json("$.questions[1].correctAnswer")).isEqualTo("0.5|1/2");
    assertThat(
            api.multipart(
                    portal + "/" + assignmentId + "/submit",
                    parent,
                    Map.of("answers", List.of(answers)),
                    List.of())
                .status())
        .isEqualTo(409);

    // 학원: 제출 목록 → 서술형 채점
    Response pending = api.get("/api/v1/academy/worksheet-assignments?status=SUBMITTED", owner);
    assertThat((List<String>) pending.json("$[*].id")).contains(assignmentId);
    Response detail = api.get("/api/v1/academy/worksheet-assignments/" + assignmentId, owner);
    assertThat((Double) detail.json("$.questions[0].response.score")).isEqualTo(2.0);
    Response tooHigh =
        api.put(
            "/api/v1/academy/worksheet-assignments/" + assignmentId + "/grade",
            owner,
            Map.of("scores", List.of(Map.of("questionId", qids.get(2), "score", 5))));
    assertThat(tooHigh.status()).isEqualTo(400);
    Response graded =
        api.put(
            "/api/v1/academy/worksheet-assignments/" + assignmentId + "/grade",
            owner,
            Map.of(
                "scores",
                List.of(Map.of("questionId", qids.get(2), "score", 1)),
                "feedback",
                "잘했어요"));
    assertThat(graded.status()).as(graded.body()).isEqualTo(200);
    assertThat((String) graded.json("$.status")).isEqualTo("GRADED");
    assertThat((Double) graded.json("$.score")).isEqualTo(4.0);
    assertThat((Double) graded.json("$.maxScore")).isEqualTo(4.0);

    Response result = api.get(portal + "/" + assignmentId, parent);
    assertThat((String) result.json("$.feedback")).isEqualTo("잘했어요");
    assertThat((Double) result.json("$.score")).isEqualTo(4.0);

    Response rows = api.get(WS, owner);
    assertThat((List<Integer>) rows.json("$[?(@.id == '" + worksheetId + "')].gradedCount"))
        .containsExactly(1);
    // 제출이 있는 학습지는 지울 수 없다
    assertThat(api.delete(WS + "/" + worksheetId, owner).status()).isEqualTo(409);
  }

  @Test
  @DisplayName("첨부 자료로 생성 → 사진 제출 → 학원·포털에서 사진 내려받기, 보내기 취소, 복사")
  void fileGenerationAndImageSubmission() {
    Map<String, Object> unit = mathUnit("일차방정식");
    MockMultipartFile source =
        new MockMultipartFile(
            "file",
            "연습문제.txt",
            "text/plain",
            "문제: x + 3 = 7 을 푸시오".getBytes(StandardCharsets.UTF_8));
    Response generated =
        api.multipart(
            WS + "/generate",
            owner,
            Map.of(
                "mode", List.of("FILE"),
                "subjectId", List.of((String) unit.get("subjectId")),
                "grade", List.of("중1"),
                "count", List.of("1"),
                "level", List.of("EASY"),
                "types", List.of("MULTIPLE_CHOICE"),
                "title", List.of("자료 기반 학습지")),
            List.of(source));
    assertThat(generated.status()).as(generated.body()).isEqualTo(201);
    assertThat((String) generated.json("$.title")).isEqualTo("자료 기반 학습지");
    assertThat((String) generated.json("$.sourceFileName")).isEqualTo("연습문제.txt");
    assertThat((List<String>) generated.json("$.questions[*].type"))
        .containsExactly("MULTIPLE_CHOICE");
    assertThat(fake.received().getLast().body()).contains("x + 3 = 7");
    String worksheetId = generated.json("$.id");

    // 허용하지 않는 파일
    MockMultipartFile exe =
        new MockMultipartFile("file", "a.exe", "application/octet-stream", new byte[] {1});
    assertThat(
            api.multipart(
                    WS + "/generate",
                    owner,
                    Map.of(
                        "mode", List.of("FILE"),
                        "subjectId", List.of((String) unit.get("subjectId")),
                        "grade", List.of("중1"),
                        "count", List.of("1"),
                        "level", List.of("EASY"),
                        "types", List.of("MULTIPLE_CHOICE")),
                    List.of(exe))
                .status())
        .isEqualTo(400);

    String phone = randomPhone();
    String child = createStudent("사진제출" + suffix(), phone);
    String second = createStudent("취소대상" + suffix(), randomPhone());
    String parent = joinPortal(child, phone);
    api.post(
        WS + "/" + worksheetId + "/send",
        owner,
        Map.of("studentIds", List.of(child, second), "answerMode", "IMAGE"));

    // 보내기 취소 (제출 전)
    List<String> secondIds =
        api.get(WS + "/" + worksheetId + "/assignments", owner)
            .json("$[?(@.studentId == '" + second + "')].id");
    assertThat(
            api.delete("/api/v1/academy/worksheet-assignments/" + secondIds.getFirst(), owner)
                .status())
        .isEqualTo(204);

    String portal = "/api/v1/portal/children/" + child + "/worksheets";
    String assignmentId = api.get(portal, parent).json("$[0].id");
    assertThat(
            api.multipart(portal + "/" + assignmentId + "/submit", parent, Map.of(), List.of())
                .status())
        .isEqualTo(400);
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    Response submitted =
        api.multipart(
            portal + "/" + assignmentId + "/submit",
            parent,
            Map.of(),
            List.of(new MockMultipartFile("files", "풀이.png", "image/png", png)));
    assertThat(submitted.status()).as(submitted.body()).isEqualTo(200);
    assertThat((String) submitted.json("$.status")).isEqualTo("SUBMITTED");
    String fileId = submitted.json("$.files[0].id");

    Response academyFile = api.get("/api/v1/academy/worksheet-files/" + fileId, owner);
    assertThat(academyFile.status()).isEqualTo(200);
    assertThat(academyFile.raw().getContentType()).startsWith("image/png");
    assertThat(academyFile.raw().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    assertThat(academyFile.raw().getContentAsByteArray()).isEqualTo(png);
    assertThat(
            api.get("/api/v1/portal/children/" + child + "/worksheet-files/" + fileId, parent)
                .status())
        .isEqualTo(200);
    assertThat(
            api.get("/api/v1/portal/children/" + second + "/worksheet-files/" + fileId, parent)
                .status())
        .isEqualTo(404);

    Response copy = api.post(WS + "/" + worksheetId + "/copy", owner, null);
    assertThat(copy.status()).as(copy.body()).isEqualTo(201);
    assertThat((String) copy.json("$.title")).isEqualTo("자료 기반 학습지 (복사)");
    assertThat((Integer) copy.json("$.sentCount")).isZero();
    assertThat(api.delete(WS + "/" + copy.json("$.id"), owner).status()).isEqualTo(204);
  }

  @Test
  @DisplayName("학원별 월 한도: 차단 정책에서 포함 토큰을 다 쓰면 생성할 수 없다")
  void quotaBlocks() {
    Map<String, Object> unit = mathUnit("일차방정식");
    Map<String, List<String>> params =
        Map.of(
            "mode", List.of("CURRICULUM"),
            "subjectId", List.of((String) unit.get("subjectId")),
            "grade", List.of("중1"),
            "unitIds", List.of((String) unit.get("id")),
            "count", List.of("1"),
            "level", List.of("EASY"),
            "types", List.of("MULTIPLE_CHOICE"));
    assertThat(api.multipart(WS + "/generate", owner, params, List.of()).status()).isEqualTo(201);

    String tenantId =
        platformDb
            .jdbc()
            .sql(
                "select m.tenant_id from tenant_member m join user_account u on u.id = m.user_id where u.login_id = 'owner'")
            .query(String.class)
            .single();
    Map<String, Object> override = new HashMap<>();
    override.put("includedTokens", 1);
    override.put("overagePolicy", "BLOCK");
    assertThat(
            api.put(LLM + "/billing/tenants/" + tenantId + "/override", admin, override).status())
        .isEqualTo(204);

    Response status = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) status.json("$.available")).isFalse();
    assertThat((Boolean) status.json("$.usage.blocked")).isTrue();
    Response blocked = api.multipart(WS + "/generate", owner, params, List.of());
    assertThat(blocked.status()).isEqualTo(409);
    assertThat(blocked.body()).contains("모두 썼습니다");

    Response usage = api.get(LLM + "/billing/tenants", admin);
    assertThat((List<String>) usage.json("$.rows[?(@.tenantId == '" + tenantId + "')].status"))
        .containsExactly("BLOCKED");
  }

  // ---------------------------------------------------------------------
  private Map<String, Object> mathUnit(String title) {
    List<Map<String, Object>> units =
        api.get("/api/v1/academy/curriculum", owner)
            .json("$[?(@.grade == '중1' && @.title == '" + title + "')]");
    assertThat(units).isNotEmpty();
    return units.getFirst();
  }

  @Test
  @DisplayName("AI 키를 끄면: 생성·보내기·복사 409, 포털 학습지 메뉴 꺼짐·목록 비움·열기 409 → 다시 켜면 그대로 보인다")
  void aiKeyOffDisablesWorksheets() {
    Map<String, Object> unit = mathUnit("일차방정식");
    Map<String, List<String>> params =
        Map.of(
            "mode", List.of("CURRICULUM"),
            "subjectId", List.of((String) unit.get("subjectId")),
            "grade", List.of("중1"),
            "unitIds", List.of((String) unit.get("id")),
            "count", List.of("3"),
            "level", List.of("MIXED"),
            "types", List.of("MULTIPLE_CHOICE", "SHORT_ANSWER", "ESSAY"));
    Response generated = api.multipart(WS + "/generate", owner, params, List.of());
    assertThat(generated.status()).as(generated.body()).isEqualTo(201);
    String worksheetId = generated.json("$.id");
    String phone = randomPhone();
    String child = createStudent("키꺼짐" + suffix(), phone);
    String parent = joinPortal(child, phone);
    assertThat(
            api.post(
                    WS + "/" + worksheetId + "/send",
                    owner,
                    Map.of("studentIds", List.of(child), "answerMode", "TEXT"))
                .status())
        .isEqualTo(200);
    String portal = "/api/v1/portal/children/" + child;
    assertThat((Boolean) api.get(portal + "/worksheet-feature", parent).json("$.enabled")).isTrue();
    String assignmentId = api.get(portal + "/worksheets", parent).json("$[0].id");

    // 운영사 공용 키를 끈다 (데모 학원은 자체 키가 없다)
    platformDb.jdbc().sql("update llm_setting set active_provider = null").update();
    Response status = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) status.json("$.available")).isFalse();
    assertThat((Object) status.json("$.keySource")).isNull();
    assertThat(api.multipart(WS + "/generate", owner, params, List.of()).status()).isEqualTo(409);
    assertThat(
            api.post(
                    WS + "/" + worksheetId + "/send",
                    owner,
                    Map.of("studentIds", List.of(child), "answerMode", "TEXT"))
                .status())
        .isEqualTo(409);
    assertThat(api.post(WS + "/" + worksheetId + "/copy", owner, Map.of()).status()).isEqualTo(409);
    assertThat((Boolean) api.get(portal + "/worksheet-feature", parent).json("$.enabled"))
        .isFalse();
    assertThat((List<?>) api.get(portal + "/worksheets", parent).json("$")).isEmpty();
    assertThat(api.get(portal + "/worksheets/" + assignmentId, parent).status()).isEqualTo(409);
    // 이미 보낸 학습지 목록·채점 화면은 학원에서 계속 본다
    assertThat(api.get("/api/v1/academy/worksheet-assignments", owner).status()).isEqualTo(200);

    // 다시 켜면 포털에 그대로 보인다
    assertThat(api.put(LLM + "/active", admin, Map.of("provider", "OPENAI")).status())
        .isEqualTo(200);
    assertThat((Boolean) api.get(portal + "/worksheet-feature", parent).json("$.enabled")).isTrue();
    assertThat(api.get(portal + "/worksheets/" + assignmentId, parent).status()).isEqualTo(200);
  }

  private String createStudent(String name, String guardianPhone) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중1",
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  /** 보호자 초대 → 가입 → 로그인 토큰 */
  private String joinPortal(String studentId, String phone) {
    String guardianId =
        api.get(STUDENTS + "/" + studentId + "/detail", owner).json("$.student.guardians[0].id");
    Response invite =
        api.post(
            STUDENTS + "/" + studentId + "/guardians/" + guardianId + "/portal-invite",
            owner,
            Map.of());
    assertThat(invite.status()).as(invite.body()).isEqualTo(200);
    String token = invite.json("$.token");
    String loginId = "ws" + suffix().substring(0, 6);
    Response accepted =
        api.post(
            "/api/v1/public/portal-invitations/" + token + "/accept",
            null,
            Map.of(
                "phoneLast4",
                phone.substring(phone.length() - 4),
                "loginId",
                loginId,
                "password",
                "parent-pass-1234"));
    assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
    return api.loginToTenant(loginId, "parent-pass-1234");
  }

  private static String randomPhone() {
    return "010-8"
        + String.format("%03d", (int) (Math.random() * 1000))
        + "-"
        + String.format("%04d", (int) (Math.random() * 10000));
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
