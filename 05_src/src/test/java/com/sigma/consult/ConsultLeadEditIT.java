package com.sigma.consult;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 상담 문의 연락처 원문 조회(감사 로그)와 문의 수정. */
class ConsultLeadEditIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("목록은 연락처를 가리고, 원문 조회는 감사 로그에 남으며, 문의를 수정하면 연락처·예약이 바뀐다")
  void revealAndEdit() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    String suffix = String.format("%04d", System.nanoTime() % 10000);
    var created =
        api.post(
            "/api/v1/academy/leads",
            owner,
            Map.of("studentName", "수정" + suffix, "phone", "010-1111-" + suffix, "grade", "중1"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = JsonPath.parse(created.body()).read("$", String.class);

    var pii = api.get("/api/v1/academy/leads/" + id + "/pii", owner);
    assertThat(pii.status()).as(pii.body()).isEqualTo(200);
    assertThat(JsonPath.<String>read(pii.body(), "$.phone")).isEqualTo("010-1111-" + suffix);
    Integer audited =
        platformDb
            .jdbc()
            .sql(
                "select count(*) from audit_log where action = 'CONSULT_PII_READ' and target_id = ?::uuid")
            .param(id)
            .query(Integer.class)
            .single();
    assertThat(audited).isEqualTo(1);

    Map<String, Object> body = new HashMap<>();
    body.put("studentName", "수정됨" + suffix);
    body.put("guardianName", "보호자");
    body.put("phone", "010-2222-" + suffix);
    body.put("school", "신갈중");
    body.put("grade", "중2");
    body.put("interest", "영어");
    body.put("source", "지인 소개");
    body.put("scheduledAt", Instant.now().plus(2, ChronoUnit.DAYS).toString());
    body.put("memo", "수정 메모");
    var updated = api.put("/api/v1/academy/leads/" + id, owner, body);
    assertThat(updated.status()).as(updated.body()).isEqualTo(204);

    List<Map<String, Object>> row =
        JsonPath.read(api.get("/api/v1/academy/leads", owner).body(), "$[?(@.id == '" + id + "')]");
    assertThat(row.getFirst().get("studentName")).isEqualTo("수정됨" + suffix);
    assertThat(row.getFirst().get("status")).isEqualTo("SCHEDULED");
    assertThat(row.getFirst().get("memo")).isEqualTo("수정 메모");
    assertThat(row.getFirst().get("assignee")).isNotEqualTo("-");
    assertThat(
            JsonPath.<String>read(
                api.get("/api/v1/academy/leads/" + id + "/pii", owner).body(), "$.phone"))
        .isEqualTo("010-2222-" + suffix);

    body.put("phone", "12345");
    assertThat(api.put("/api/v1/academy/leads/" + id, owner, body).status()).isEqualTo(400);
  }
}
