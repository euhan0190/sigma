package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학습 관리 > 과제: 학생을 골라 과제를 내고, 등록한 뒤 학생을 더하거나 뺀다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class AssignmentPerStudentIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("학생 선택 과제: 고른 학생에게만 미제출 행 → 학생 추가·빼기, 반·학생 둘 다 없으면 거부")
  void perStudent() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    List<String> ids =
        api.get("/api/v1/academy/students?q=", owner).json("$[?(@.status == 'ENROLLED')].id");
    assertThat(ids).hasSizeGreaterThan(2);
    String due = Instant.now().plus(3, ChronoUnit.DAYS).toString();

    // 반 없이 학생 2명에게
    Map<String, Object> body = new HashMap<>();
    body.put("studentIds", List.of(ids.get(0), ids.get(1)));
    body.put("title", "개별 과제 " + System.nanoTime());
    body.put("dueAt", due);
    var created = api.post("/api/v1/academy/assignments", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$");

    List<String> subs =
        api.get("/api/v1/academy/assignments/" + id + "/submissions", owner).json("$[*].studentId");
    assertThat(subs).containsExactlyInAnyOrder(ids.get(0), ids.get(1));
    List<Map<String, Object>> row =
        api.get("/api/v1/academy/assignments", owner).json("$[?(@.id == '" + id + "')]");
    assertThat(row.getFirst())
        .containsEntry("target", "STUDENTS")
        .containsEntry("className", "개별 과제")
        .containsEntry("total", 2);
    assertThat((List<?>) row.getFirst().get("students")).hasSize(2);

    // 학생 추가 (이미 받은 학생은 그대로) → 빼기
    var added =
        api.post(
            "/api/v1/academy/assignments/" + id + "/students",
            owner,
            Map.of("studentIds", List.of(ids.get(1), ids.get(2))));
    assertThat(added.status()).as(added.body()).isEqualTo(204);
    assertThat(
            (List<?>)
                api.get("/api/v1/academy/assignments/" + id + "/submissions", owner).json("$[*]"))
        .hasSize(3);
    assertThat(
            api.delete("/api/v1/academy/assignments/" + id + "/students/" + ids.get(0), owner)
                .status())
        .isEqualTo(204);
    assertThat(
            (List<String>)
                api.get("/api/v1/academy/assignments/" + id + "/submissions", owner)
                    .json("$[*].studentId"))
        .containsExactlyInAnyOrder(ids.get(1), ids.get(2));
    assertThat(
            api.delete("/api/v1/academy/assignments/" + id + "/students/" + ids.get(0), owner)
                .status())
        .isEqualTo(404);

    // 반도 학생도 없으면 거부
    Map<String, Object> empty = new HashMap<>();
    empty.put("title", "빈 과제");
    empty.put("dueAt", due);
    assertThat(api.post("/api/v1/academy/assignments", owner, empty).status()).isEqualTo(400);
  }
}
