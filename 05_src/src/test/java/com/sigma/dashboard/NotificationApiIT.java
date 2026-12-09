package com.sigma.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 상단 알림(종 아이콘): 실제 데이터로 만든 알림과 직원별 읽음 표시. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class NotificationApiIT extends IntegrationTestSupport {

  private static final String INBOX = "/api/v1/academy/notifications";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("수강료가 없는 재원생이 생기면 알림이 뜨고, 읽으면 unread가 줄며, 상황이 바뀌면 다시 뜬다")
  void tuitionMissingNotificationAndReadState() {
    createStudent("알림학생" + suffix());
    Response first = api.get(INBOX, owner);
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    List<String> keys = first.json("$.items[?(@.code == 'TUITION_MISSING')].key");
    assertThat(keys).hasSize(1);
    assertThat((List<String>) first.json("$.items[?(@.code == 'TUITION_MISSING')].link"))
        .containsExactly("/billing/tuition");
    int unread = first.json("$.unread");
    assertThat(unread).isPositive();

    Response read = api.post(INBOX + "/read", owner, Map.of("keys", keys));
    assertThat(read.status()).as(read.body()).isEqualTo(200);
    assertThat((Integer) read.json("$.unread")).isEqualTo(unread - 1);
    assertThat((List<Boolean>) read.json("$.items[?(@.code == 'TUITION_MISSING')].read"))
        .containsExactly(true);

    // 수강료 미등록 학생이 한 명 더 생기면 새 알림(다른 키)으로 다시 보인다
    createStudent("알림학생" + suffix());
    Response again = api.get(INBOX, owner);
    assertThat((List<String>) again.json("$.items[?(@.code == 'TUITION_MISSING')].key"))
        .doesNotContainAnyElementsOf(keys);
    assertThat((List<Boolean>) again.json("$.items[?(@.code == 'TUITION_MISSING')].read"))
        .containsExactly(false);
  }

  @Test
  @DisplayName("심각도 순(CRITICAL → WARNING → INFO)으로 정렬되고, 읽음 요청 검증")
  void orderAndValidation() {
    Response r = api.get(INBOX, owner);
    List<String> severities = r.json("$.items[*].severity");
    List<String> order = List.of("CRITICAL", "WARNING", "INFO");
    assertThat(severities).isSortedAccordingTo((a, b) -> order.indexOf(a) - order.indexOf(b));
    assertThat(api.post(INBOX + "/read", owner, Map.of("keys", List.of(""))).status())
        .isEqualTo(400);
    assertThat(api.post(INBOX + "/read", owner, Map.of()).status()).isEqualTo(400);
  }

  @Test
  @DisplayName("로그인하지 않으면 401")
  void requiresLogin() {
    assertThat(api.get(INBOX, null).status()).isEqualTo(401);
  }

  private void createStudent(String name) {
    Response r =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name",
                name,
                "guardian",
                Map.of(
                    "name", "보호자", "phone", "010-0000-" + (1000 + (int) (Math.random() * 8999)))));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
