package com.sigma.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** 학원 AI 에이전트: 학원 자체 키가 있어야 쓸 수 있고(공용 키로는 불가), AI가 고른 조회 도구를 실행해 결과를 다음 호출에 넘긴다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class AcademyAgentIT extends IntegrationTestSupport {

  private static final String AGENT = "/api/v1/academy/ai-agent";
  private static final String SETTINGS = "/api/v1/academy/settings/llm";
  private static final String LLM = "/api/v1/platform/integrations/llm";

  @Autowired WebApplicationContext context;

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
    cleanUp();
  }

  @AfterEach
  void tearDown() {
    if (fake != null) {
      fake.close();
    }
    cleanUp();
  }

  private void cleanUp() {
    platformDb.jdbc().sql("delete from tenant_agent_preset").update();
    platformDb.jdbc().sql("delete from tenant_agent_setting").update();
    platformDb.jdbc().sql("delete from tenant_llm_setting").update();
    platformDb.jdbc().sql("delete from tenant_llm_provider").update();
    platformDb.jdbc().sql("update llm_setting set active_provider = null").update();
    platformDb
        .jdbc()
        .sql("update llm_provider_setting set enabled = false, base_url = null, api_key_enc = null")
        .update();
  }

  private static Map<String, Object> chat(String text) {
    return Map.of("messages", List.of(Map.of("role", "user", "content", text)));
  }

  private static String gemini(String text) {
    return JsonMapper.shared()
        .writeValueAsString(
            Map.of(
                "candidates",
                List.of(
                    Map.of(
                        "content",
                        Map.of("parts", List.of(Map.of("text", text))),
                        "finishReason",
                        "STOP")),
                "usageMetadata",
                Map.of("promptTokenCount", 100, "candidatesTokenCount", 20)));
  }

  @Test
  @DisplayName("학원 키가 없으면(운영사 공용 키만 있어도) 에이전트를 쓸 수 없다")
  void requiresTenantKey() {
    Response none = api.get(AGENT + "/status", owner);
    assertThat(none.status()).as(none.body()).isEqualTo(200);
    assertThat((Boolean) none.json("$.available")).isFalse();

    api.put(
        LLM + "/providers/OPENAI",
        admin,
        Map.of("enabled", true, "apiKey", "sk-shared-1111", "baseUrl", fake.baseUrl()));
    api.put(LLM + "/active", admin, Map.of("provider", "OPENAI"));
    assertThat((Boolean) api.get(AGENT + "/status", owner).json("$.available")).isFalse();
    assertThat(api.post(AGENT + "/chat", owner, chat("이번 달 요약")).status()).isEqualTo(409);
    assertThat(fake.received()).isEmpty();
  }

  @Test
  @DisplayName("학원 키로 AI가 고른 도구를 모두 실행하고, 결과를 다음 호출에 넘겨 답을 받는다")
  void runsToolsWithTenantKey() {
    api.put(
        SETTINGS + "/providers/GEMINI",
        owner,
        Map.of("enabled", true, "apiKey", "AIza-tenant-key-7777", "baseUrl", fake.baseUrl()));
    api.put(SETTINGS + "/active", owner, Map.of("provider", "GEMINI"));
    Response status = api.get(AGENT + "/status", owner);
    assertThat((Boolean) status.json("$.available")).as(status.body()).isTrue();
    assertThat((String) status.json("$.provider")).isEqualTo("GEMINI");

    String studentId =
        platformDb
            .jdbc()
            .sql(
                """
                select s.id::text from student s
                  join tenant_member m on m.tenant_id = s.tenant_id
                  join user_account u on u.id = m.user_id
                 where u.login_id = 'owner' order by s.name limit 1
                """)
            .query(String.class)
            .single();
    AtomicInteger calls = new AtomicInteger();
    fake.respond(
        200,
        r ->
            gemini(
                switch (calls.incrementAndGet()) {
                  case 1 ->
                      "{\"calls\":[{\"tool\":\"academy_overview\",\"args\":{}},{\"tool\":\"monthly_trend\",\"args\":{\"months\":3}},{\"tool\":\"class_stats\",\"args\":{}},{\"tool\":\"find_students\",\"args\":{\"query\":\"김\",\"status\":\"ENROLLED\"}}]}";
                  case 2 ->
                      "```json\n{\"calls\":[{\"tool\":\"student_report\",\"args\":{\"studentId\":\""
                          + studentId
                          + "\"}},{\"tool\":\"attendance_alerts\",\"args\":{\"days\":60}},{\"tool\":\"learning_alerts\",\"args\":{}},{\"tool\":\"unpaid_invoices\",\"args\":{}}]}\n```";
                  case 3 -> "{\"calls\":[{\"tool\":\"drop_tables\",\"args\":{}}]}";
                  default -> "{\"answer\":\"## 이번 달 요약\\n재원생 현황입니다.\"}";
                }));

    Response reply = api.post(AGENT + "/chat", owner, chat("이번 달 운영 요약해 줘"));
    assertThat(reply.status()).as(reply.body()).isEqualTo(200);
    assertThat((String) reply.json("$.answer")).startsWith("## 이번 달 요약");
    assertThat((List<String>) reply.json("$.steps[*].tool"))
        .containsExactly(
            "academy_overview",
            "monthly_trend",
            "class_stats",
            "find_students",
            "student_report",
            "attendance_alerts",
            "learning_alerts",
            "unpaid_invoices",
            "drop_tables");
    assertThat((List<Boolean>) reply.json("$.steps[0:8].ok")).containsOnly(true);
    assertThat((Boolean) reply.json("$.steps[8].ok")).isFalse();
    assertThat((Integer) reply.json("$.inputTokens")).isEqualTo(400);

    // 두 번째 호출부터 도구 결과가 프롬프트에 실린다 (학생 리포트에는 연락처를 싣지 않는다)
    String third = fake.received().get(2).body();
    assertThat(third).contains("academy_overview").contains("student_report");
    assertThat(third).doesNotContain("phone_enc").doesNotContain("birth_date");
    assertThat(fake.received().getLast().header("x-goog-api-key"))
        .isEqualTo("AIza-tenant-key-7777");
    assertThat(
            platformDb
                .jdbc()
                .sql("select count(*) from llm_usage_log where purpose = 'AI_AGENT' and ok")
                .query(Long.class)
                .single())
        .isGreaterThanOrEqualTo(4);
  }

  @Test
  @DisplayName("빠른 질문: 기본값 → 학원이 바꾸면 그 목록(비워 둘 수도 있음) → 기본값 복원")
  void managesPresets() {
    Response defaults = api.get(AGENT + "/presets", owner);
    assertThat(defaults.status()).as(defaults.body()).isEqualTo(200);
    assertThat((Boolean) defaults.json("$.customized")).isFalse();
    assertThat((List<String>) defaults.json("$.presets[*].label")).contains("이번 달 운영 요약");

    Response saved =
        api.put(
            AGENT + "/presets",
            owner,
            Map.of(
                "presets",
                List.of(
                    Map.of("label", "중등 출결", "prompt", "중학생 이번 달 출석률을 알려 줘."),
                    Map.of("label", "미납", "prompt", "미납 학생을 정리해 줘."))));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((List<String>) api.get(AGENT + "/presets", owner).json("$.presets[*].label"))
        .containsExactly("중등 출결", "미납");

    Response tooLong =
        api.put(
            AGENT + "/presets",
            owner,
            Map.of("presets", List.of(Map.of("label", "가".repeat(21), "prompt", "x"))));
    assertThat(tooLong.status()).isEqualTo(400);

    Response empty = api.put(AGENT + "/presets", owner, Map.of("presets", List.of()));
    assertThat((Boolean) empty.json("$.customized")).isTrue();
    assertThat((List<Object>) empty.json("$.presets")).isEmpty();

    Response reset = api.delete(AGENT + "/presets", owner);
    assertThat(reset.status()).as(reset.body()).isEqualTo(200);
    assertThat((Boolean) reset.json("$.customized")).isFalse();
  }

  @Test
  @DisplayName("학생 리포트 작성 지침: 기본값 → 학원 지침 저장 시 시스템 프롬프트에 실림 → 기본값 복원")
  void customReportPrompt() {
    Response def = api.get(AGENT + "/report-prompt", owner);
    assertThat(def.status()).as(def.body()).isEqualTo(200);
    assertThat((Boolean) def.json("$.customized")).isFalse();
    assertThat((String) def.json("$.prompt")).contains("종합 의견");

    Response saved =
        api.put(AGENT + "/report-prompt", owner, Map.of("prompt", "반드시 세 문단으로, 칭찬을 먼저 씁니다."));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((Boolean) saved.json("$.customized")).isTrue();
    // 빠른 질문은 그대로 기본값
    assertThat((Boolean) api.get(AGENT + "/presets", owner).json("$.customized")).isFalse();

    api.put(
        SETTINGS + "/providers/GEMINI",
        owner,
        Map.of("enabled", true, "apiKey", "AIza-tenant-key-7777", "baseUrl", fake.baseUrl()));
    api.put(SETTINGS + "/active", owner, Map.of("provider", "GEMINI"));
    fake.respond(200, r -> gemini("{\"answer\":\"ok\"}"));
    Response reply = api.post(AGENT + "/chat", owner, chat("리포트 써 줘"));
    assertThat(reply.status()).as(reply.body()).isEqualTo(200);
    assertThat(fake.received().getLast().body()).contains("반드시 세 문단으로").doesNotContain("종합 의견");

    assertThat(api.put(AGENT + "/report-prompt", owner, Map.of("prompt", " ")).status())
        .isEqualTo(400);
    Response reset = api.delete(AGENT + "/report-prompt", owner);
    assertThat((Boolean) reset.json("$.customized")).isFalse();
  }
}
