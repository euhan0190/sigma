package com.sigma.lesson;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 반 목록의 수강생 이름(시간표 표시용)과 담당 강사 변경. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ClassTeacherIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("반 목록에 수강생이 나오고, 담당 강사를 바꾸면 반 목록에 반영된다")
  void rosterAndTeacher() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    Response list = api.get("/api/v1/academy/class-groups", owner);
    assertThat(list.status()).as(list.body()).isEqualTo(200);
    List<Map<String, Object>> classes = list.json("$[?(@.status == 'ACTIVE' && @.enrolled > 0)]");
    assertThat(classes).isNotEmpty();
    Map<String, Object> c = classes.getFirst();
    assertThat((List<?>) c.get("students")).hasSize((Integer) c.get("enrolled"));

    String memberId = api.get("/api/v1/auth/me", owner).json("$.member.id");
    String id = (String) c.get("id");
    Response changed =
        api.put(
            "/api/v1/academy/class-groups/" + id + "/teacher",
            owner,
            Map.of("teacherId", memberId));
    assertThat(changed.status()).as(changed.body()).isEqualTo(204);
    Response after = api.get("/api/v1/academy/class-groups", owner);
    assertThat((List<String>) after.json("$[?(@.id == '" + id + "')].teacherId"))
        .containsExactly(memberId);

    Map<String, Object> none = new HashMap<>();
    none.put("teacherId", "00000000-0000-0000-0000-000000000000");
    assertThat(api.put("/api/v1/academy/class-groups/" + id + "/teacher", owner, none).status())
        .isEqualTo(404);
  }
}
