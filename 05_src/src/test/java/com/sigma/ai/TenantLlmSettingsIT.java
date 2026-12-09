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
import tools.jackson.databind.json.JsonMapper;

/** 학원 설정 > AI 연동: 학원 자체 키(끝 4자리만), 키 선택 순서(학원 키 → 운영사 공용 키 → 없음), 학원 키는 운영사 한도를 받지 않는다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class TenantLlmSettingsIT extends IntegrationTestSupport {

  private static final String SETTINGS = "/api/v1/academy/settings/llm";
  private static final String LLM = "/api/v1/platform/integrations/llm";
  private static final String WS = "/api/v1/academy/worksheets";
  private static final String SHEET =
      "{\"title\":\"t\",\"questions\":[{\"type\":\"SHORT_ANSWER\",\"stem\":\"1+1=?\",\"answer\":\"2\",\"level\":\"EASY\"}]}";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;
  private String admin;
  private FakeVendorServer fake;
  private String tenantId;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    admin = api.loginToPlatform("admin", "test-admin-1234");
    fake = new FakeVendorServer();
    tenantId =
        platformDb
            .jdbc()
            .sql(
                "select m.tenant_id::text from tenant_member m join user_account u on u.id = m.user_id where u.login_id = 'owner'")
            .query(String.class)
            .single();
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
    platformDb.jdbc().sql("delete from tenant_llm_setting").update();
    platformDb.jdbc().sql("delete from tenant_llm_provider").update();
    platformDb.jdbc().sql("delete from llm_tenant_quota").update();
    platformDb.jdbc().sql("update llm_setting set active_provider = null").update();
    platformDb
        .jdbc()
        .sql("update llm_provider_setting set enabled = false, base_url = null, api_key_enc = null")
        .update();
  }

  @Test
  @DisplayName("학원 키를 등록하면 그 키로 부르고(끝 4자리만 보임), 운영사 월 한도에 막히지 않으며, 사용 기록은 학원 키로 남는다")
  void tenantKeyBypassesQuota() {
    Response empty = api.get(SETTINGS, owner);
    assertThat(empty.status()).as(empty.body()).isEqualTo(200);
    assertThat((Object) empty.json("$.keySource")).isNull();
    assertThat((Boolean) empty.json("$.useShared")).isTrue();
    assertThat((List<String>) empty.json("$.providers[*].provider"))
        .containsExactly("CLAUDE", "OPENAI", "GEMINI", "DEEPSEEK");
    Response unavailable = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) unavailable.json("$.available")).isFalse();
    assertThat((String) unavailable.json("$.message")).contains("학원 설정");

    assertThat(api.put(SETTINGS + "/active", owner, Map.of("provider", "GEMINI")).status())
        .isEqualTo(400);
    Response saved =
        api.put(
            SETTINGS + "/providers/GEMINI",
            owner,
            Map.of("enabled", true, "apiKey", "AIza-tenant-key-5555", "baseUrl", fake.baseUrl()));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat(saved.body()).doesNotContain("AIza-tenant-key");
    assertThat((String) saved.json("$.providers[2].apiKey.last4")).isEqualTo("5555");
    Response active = api.put(SETTINGS + "/active", owner, Map.of("provider", "GEMINI"));
    assertThat((String) active.json("$.keySource")).isEqualTo("TENANT");

    // 운영사 한도: 포함 0 토큰·차단이어도 학원 키는 쓸 수 있다
    Map<String, Object> override = new HashMap<>();
    override.put("includedTokens", 0);
    override.put("overagePolicy", "BLOCK");
    api.put(LLM + "/billing/tenants/" + tenantId + "/override", admin, override);

    Response status = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) status.json("$.available")).as(status.body()).isTrue();
    assertThat((String) status.json("$.keySource")).isEqualTo("TENANT");
    assertThat((Object) status.json("$.usage")).isNull();

    fake.respond(
        200,
        r ->
            JsonMapper.shared()
                .writeValueAsString(
                    Map.of(
                        "candidates",
                        List.of(
                            Map.of(
                                "content",
                                Map.of("parts", List.of(Map.of("text", SHEET))),
                                "finishReason",
                                "STOP")),
                        "usageMetadata",
                        Map.of("promptTokenCount", 50, "candidatesTokenCount", 30))));
    Response test = api.post(SETTINGS + "/providers/GEMINI/test", owner, null);
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    assertThat(fake.received().getLast().path())
        .isEqualTo("/models/gemini-2.5-flash:generateContent");
    assertThat(fake.received().getLast().header("x-goog-api-key"))
        .isEqualTo("AIza-tenant-key-5555");

    Response generated = api.multipart(WS + "/generate", owner, params(), List.of());
    assertThat(generated.status()).as(generated.body()).isEqualTo(201);
    assertThat((String) generated.json("$.provider")).isEqualTo("GEMINI");

    Response mine = api.get(SETTINGS, owner);
    assertThat((Integer) mine.json("$.ownUsage.calls")).isGreaterThanOrEqualTo(2);
    Response billing = api.get(LLM + "/billing/tenants", admin);
    assertThat(
            (List<Boolean>) billing.json("$.rows[?(@.tenantId == '" + tenantId + "')].usesOwnKey"))
        .containsExactly(true);
    assertThat(
            (List<Integer>) billing.json("$.rows[?(@.tenantId == '" + tenantId + "')].ownKeyCalls"))
        .allMatch(n -> n >= 2);
    assertThat((List<String>) api.get(LLM, admin).json("$.recent[*].keySource")).contains("TENANT");
  }

  @Test
  @DisplayName("학원 키가 없으면 운영사 공용 키를 쓰고, 공용 사용을 끄면 AI를 쓸 수 없다")
  void sharedKeyFallbackAndOptOut() {
    api.put(
        LLM + "/providers/OPENAI",
        admin,
        Map.of("enabled", true, "apiKey", "sk-shared-1111", "baseUrl", fake.baseUrl()));
    api.put(LLM + "/active", admin, Map.of("provider", "OPENAI"));

    Response shared = api.get(WS + "/ai-status", owner);
    assertThat((String) shared.json("$.keySource")).isEqualTo("PLATFORM");
    assertThat((Object) shared.json("$.usage.month")).isNotNull();
    Response view = api.get(SETTINGS, owner);
    assertThat((Boolean) view.json("$.sharedAvailable")).isTrue();
    assertThat((String) view.json("$.sharedProviderLabel")).isEqualTo("OpenAI");

    Response optOut = api.put(SETTINGS + "/use-shared", owner, Map.of("useShared", false));
    assertThat(optOut.status()).as(optOut.body()).isEqualTo(200);
    assertThat((Object) optOut.json("$.keySource")).isNull();
    Response off = api.get(WS + "/ai-status", owner);
    assertThat((Boolean) off.json("$.available")).isFalse();
    assertThat(api.multipart(WS + "/generate", owner, params(), List.of()).status()).isEqualTo(409);

    api.put(SETTINGS + "/use-shared", owner, Map.of("useShared", true));
    assertThat((String) api.get(WS + "/ai-status", owner).json("$.keySource"))
        .isEqualTo("PLATFORM");
  }

  private Map<String, List<String>> params() {
    List<Map<String, Object>> units =
        api.get("/api/v1/academy/curriculum", owner)
            .json("$[?(@.grade == '중1' && @.title == '일차방정식')]");
    return Map.of(
        "mode", List.of("CURRICULUM"),
        "subjectId", List.of((String) units.getFirst().get("subjectId")),
        "grade", List.of("중1"),
        "unitIds", List.of((String) units.getFirst().get("id")),
        "count", List.of("1"),
        "level", List.of("EASY"),
        "types", List.of("SHORT_ANSWER"));
  }
}
