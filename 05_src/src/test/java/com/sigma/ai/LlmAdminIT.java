package com.sigma.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 운영 콘솔 AI(LLM) 연동: 키 저장(끝 4자리만), 사용 공급자 선택, 연결 테스트(가짜 서버), 요금제·학원별 한도. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class LlmAdminIT extends IntegrationTestSupport {

  private static final String BASE = "/api/v1/platform/integrations/llm";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String admin;
  private FakeVendorServer fake;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    fake = new FakeVendorServer();
  }

  @AfterEach
  void tearDown() {
    if (fake != null) {
      fake.close();
    }
    // 다른 테스트에 영향이 없게 AI를 끈다
    platformDb.jdbc().sql("update llm_setting set active_provider = null").update();
    platformDb
        .jdbc()
        .sql("update llm_provider_setting set enabled = false, base_url = null, api_key_enc = null")
        .update();
    platformDb
        .jdbc()
        .sql(
            "update llm_plan_quota set included_tokens = 1000000, overage_policy = 'CHARGE', overage_price_per_1k = 30, overage_cap_tokens = 2000000 where plan_id = (select id from plan where code = 'STANDARD')")
        .update();
  }

  @Test
  @DisplayName("API 키는 끝 4자리만 돌려주고, 키가 있고 켜진 공급자만 사용 공급자로 고를 수 있다")
  void saveMaskActivate() {
    Response view = api.get(BASE, admin);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((List<String>) view.json("$.providers[*].provider"))
        .containsExactly("CLAUDE", "OPENAI", "GEMINI", "DEEPSEEK");
    assertThat((String) view.json("$.providers[0].defaultModel")).isEqualTo("claude-opus-5-5");

    // 키 없이 켜기 → 400, 키 없는 공급자 선택 → 400
    assertThat(api.put(BASE + "/providers/OPENAI", admin, Map.of("enabled", true)).status())
        .isEqualTo(400);
    assertThat(api.put(BASE + "/active", admin, Map.of("provider", "OPENAI")).status())
        .isEqualTo(400);

    Response saved =
        api.put(
            BASE + "/providers/OPENAI",
            admin,
            Map.of(
                "enabled",
                true,
                "model",
                "gpt-test",
                "apiKey",
                "sk-secret-value-9876",
                "baseUrl",
                fake.baseUrl()));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat(saved.body()).doesNotContain("sk-secret-value");
    assertThat((String) saved.json("$.providers[1].apiKey.last4")).isEqualTo("9876");
    assertThat((Boolean) saved.json("$.providers[1].apiKey.configured")).isTrue();

    Response active = api.put(BASE + "/active", admin, Map.of("provider", "OPENAI"));
    assertThat(active.status()).as(active.body()).isEqualTo(200);
    assertThat((String) active.json("$.activeProvider")).isEqualTo("OPENAI");

    // 연결 테스트: OpenAI 형식 요청
    fake.respond(
        200,
        r ->
            """
            {"choices":[{"message":{"content":"{\\"ok\\":true}"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":12,"completion_tokens":3}}
            """);
    Response test = api.post(BASE + "/providers/OPENAI/test", admin, null);
    assertThat(test.status()).as(test.body()).isEqualTo(200);
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    FakeVendorServer.Received req = fake.received().getLast();
    assertThat(req.path()).isEqualTo("/chat/completions");
    assertThat(req.header("Authorization")).isEqualTo("Bearer sk-secret-value-9876");
    assertThat(req.body()).contains("\"model\":\"gpt-test\"").contains("json_object");

    Response after = api.get(BASE, admin);
    assertThat((String) after.json("$.providers[1].status")).isEqualTo("OK");
    assertThat((Integer) after.json("$.usage.calls")).isGreaterThanOrEqualTo(1);
    assertThat((String) after.json("$.recent[0].tenantName")).isEqualTo("운영 콘솔");

    // 공급자 오류는 실패로 기록
    fake.respond(401, r -> "{\"error\":{\"message\":\"bad key\"}}");
    Response failed = api.post(BASE + "/providers/OPENAI/test", admin, null);
    assertThat((Boolean) failed.json("$.ok")).isFalse();
    assertThat((String) failed.json("$.message")).contains("API 키");

    // 끄면 사용 공급자도 해제
    Response off = api.put(BASE + "/providers/OPENAI", admin, Map.of("enabled", false));
    assertThat((Object) off.json("$.activeProvider")).isNull();
  }

  @Test
  @DisplayName("Claude는 공식 SDK로 /v1/messages 를 부른다 (x-api-key, 기본 모델)")
  void claudeViaSdk() {
    fake.respond(
        200,
        r ->
            """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
             "content":[{"type":"text","text":"{\\"ok\\":true}"}],"stop_reason":"end_turn","stop_sequence":null,
             "usage":{"input_tokens":20,"output_tokens":4}}
            """);
    api.put(
        BASE + "/providers/CLAUDE",
        admin,
        Map.of("enabled", true, "apiKey", "sk-ant-test-1234", "baseUrl", fake.baseUrl()));
    Response test = api.post(BASE + "/providers/CLAUDE/test", admin, null);
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    FakeVendorServer.Received req = fake.received().getLast();
    assertThat(req.path()).isEqualTo("/v1/messages");
    assertThat(req.header("x-api-key")).isEqualTo("sk-ant-test-1234");
    assertThat(req.body())
        .contains("\"model\":\"claude-opus-5-5\"")
        .contains("\"effort\":\"medium\"")
        .contains("\"fallbacks\":\"default\"");
    assertThat(req.header("anthropic-beta")).contains("server-side-fallback-2026-07-01");
  }

  @Test
  @DisplayName("요금제별 AI 한도를 바꾸고, 학원별 예외를 저장·삭제하며, 학원별 월 사용량을 본다")
  void billing() {
    Response plans = api.get(BASE + "/billing/plans", admin);
    assertThat(plans.status()).as(plans.body()).isEqualTo(200);
    assertThat((List<String>) plans.json("$[*].planCode")).contains("BASIC", "STANDARD", "PREMIUM");

    Map<String, Object> standard = new HashMap<>();
    standard.put("aiEnabled", true);
    standard.put("includedTokens", 500_000);
    standard.put("overagePolicy", "CHARGE");
    standard.put("overagePricePer1k", 25);
    standard.put("overageCapTokens", 1_000_000);
    Response savedPlan = api.put(BASE + "/billing/plans/STANDARD", admin, standard);
    assertThat(savedPlan.status()).as(savedPlan.body()).isEqualTo(200);
    assertThat((List<Integer>) savedPlan.json("$[?(@.planCode == 'STANDARD')].includedTokens"))
        .containsExactly(500_000);

    Response usage = api.get(BASE + "/billing/tenants", admin);
    assertThat(usage.status()).as(usage.body()).isEqualTo(200);
    String tenantId = usage.json("$.rows[0].tenantId");
    assertThat((String) usage.json("$.month")).matches("\\d{4}-\\d{2}");

    Map<String, Object> override = new HashMap<>();
    override.put("aiEnabled", false);
    override.put("memo", "체험 학원");
    assertThat(
            api.put(BASE + "/billing/tenants/" + tenantId + "/override", admin, override).status())
        .isEqualTo(204);
    assertThat(
            (Boolean)
                api.get(BASE + "/billing/tenants/" + tenantId + "/override", admin)
                    .json("$.aiEnabled"))
        .isFalse();
    Response rows = api.get(BASE + "/billing/tenants", admin);
    assertThat((List<String>) rows.json("$.rows[?(@.tenantId == '" + tenantId + "')].status"))
        .containsExactly("DISABLED");

    Map<String, Object> clear = new HashMap<>();
    clear.put("aiEnabled", null);
    assertThat(api.put(BASE + "/billing/tenants/" + tenantId + "/override", admin, clear).status())
        .isEqualTo(204);
    assertThat(
            (Object)
                api.get(BASE + "/billing/tenants/" + tenantId + "/override", admin)
                    .json("$.aiEnabled"))
        .isNull();

    // 학원 계정은 운영 콘솔 API를 쓸 수 없다
    String owner = api.loginToTenant("owner", "owner123!");
    assertThat(api.get(BASE, owner).status()).isEqualTo(403);
  }
}
