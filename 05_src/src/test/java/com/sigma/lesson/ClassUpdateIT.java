package com.sigma.lesson;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 반 정보 수정: 이름·정원·시간표를 바꾸면 반 목록과 오늘 수업 회차에 반영된다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ClassUpdateIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("반 정보를 수정하면 목록과 오늘 회차가 새 시간표로 바뀌고, 정원은 수강생보다 적게 정할 수 없다")
  void updateClassInfo() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    List<Map<String, Object>> classes =
        api.get("/api/v1/academy/class-groups", owner)
            .json("$[?(@.status == 'ACTIVE' && @.enrolled > 1)]");
    assertThat(classes).isNotEmpty();
    Map<String, Object> c = classes.getFirst();
    String id = (String) c.get("id");
    int enrolled = (Integer) c.get("enrolled");

    // 매일 06:10~07:00 으로 바꾸면 오늘 회차도 새 시각으로 다시 만들어진다
    List<Map<String, Object>> schedule = new ArrayList<>();
    for (int d = 1; d <= 7; d++) {
      schedule.add(Map.of("dayOfWeek", d, "startTime", "06:10", "endTime", "07:00"));
    }
    Map<String, Object> body = new HashMap<>();
    body.put("name", "수정된 반");
    body.put("subjectId", c.get("subjectId"));
    body.put("grade", c.get("grade"));
    body.put("teacherId", c.get("teacherId"));
    body.put("capacity", null);
    body.put("textbook", "새 교재");
    body.put("schedule", schedule);
    Response updated = api.put("/api/v1/academy/class-groups/" + id, owner, body);
    assertThat(updated.status()).as(updated.body()).isEqualTo(204);

    Response after = api.get("/api/v1/academy/class-groups", owner);
    assertThat((List<String>) after.json("$[?(@.id == '" + id + "')].name"))
        .containsExactly("수정된 반");
    assertThat((List<Integer>) after.json("$[?(@.id == '" + id + "')].capacity"))
        .containsExactly(0);
    assertThat((List<String>) after.json("$[?(@.id == '" + id + "')].textbook"))
        .containsExactly("새 교재");
    assertThat((List<String>) after.json("$[?(@.id == '" + id + "')].scheduleText"))
        .containsExactly("월·화·수·목·금·토·일 06:10-07:00");

    String today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();
    Response lessons = api.get("/api/v1/academy/lessons?date=" + today, owner);
    assertThat(lessons.status()).as(lessons.body()).isEqualTo(200);
    List<String> starts = lessons.json("$[?(@.classGroupId == '" + id + "')].startTime");
    assertThat(starts).contains("06:10");

    // 같은 내용으로 다시 저장해도 회차가 늘지 않는다
    assertThat(api.put("/api/v1/academy/class-groups/" + id, owner, body).status()).isEqualTo(204);
    List<String> again =
        api.get("/api/v1/academy/lessons?date=" + today, owner)
            .json("$[?(@.classGroupId == '" + id + "')].startTime");
    assertThat(again).hasSameSizeAs(starts);

    body.put("capacity", enrolled - 1);
    Response tooSmall = api.put("/api/v1/academy/class-groups/" + id, owner, body);
    assertThat(tooSmall.status()).as(tooSmall.body()).isEqualTo(400);
  }
}
