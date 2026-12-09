package com.sigma.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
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

/** 대시보드 바로가기 설정 API. 데모 학원(owner)으로 실제 HTTP 경로를 검증한다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class DashboardShortcutApiIT extends IntegrationTestSupport {

  private static final String VIEW = "/api/v1/academy/dashboard/shortcuts";
  private static final String SETTINGS = "/api/v1/academy/settings/dashboard-shortcuts";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    api.delete(SETTINGS, owner);
  }

  @AfterEach
  void tearDown() {
    api.delete(SETTINGS, owner);
  }

  @Test
  @DisplayName("설정 전에는 configured=false (화면이 기본 바로가기를 쓴다)")
  void notConfiguredByDefault() {
    Response r = api.get(VIEW, owner);
    assertThat(r.status()).isEqualTo(200);
    assertThat((Boolean) r.json("$.configured")).isFalse();
    assertThat((List<Object>) r.json("$.shortcuts")).isEmpty();
  }

  @Test
  @DisplayName("순서와 표시 이름을 저장하고, 다시 저장하면 목록 전체가 바뀐다")
  void saveAndReplace() {
    Response saved =
        api.put(
            SETTINGS,
            owner,
            Map.of(
                "shortcuts",
                List.of(
                    shortcut("STUDENT_NEW", "신규 등록"),
                    shortcut("M-AC-05-1", null),
                    shortcut("M-AC-07-5", ""))));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((List<String>) saved.json("$.shortcuts[*].code"))
        .containsExactly("STUDENT_NEW", "M-AC-05-1", "M-AC-07-5");
    assertThat((String) saved.json("$.shortcuts[0].label")).isEqualTo("신규 등록");
    assertThat((Object) saved.json("$.shortcuts[2].label")).isNull();

    api.put(SETTINGS, owner, Map.of("shortcuts", List.of(shortcut("M-AC-07-5", null))));
    Response view = api.get(VIEW, owner);
    assertThat((Boolean) view.json("$.configured")).isTrue();
    assertThat((List<String>) view.json("$.shortcuts[*].code")).containsExactly("M-AC-07-5");
  }

  @Test
  @DisplayName("모두 지우면 빈 목록(바로가기 숨김), 초기화하면 기본값으로 돌아간다")
  void emptyAndReset() {
    assertThat(api.put(SETTINGS, owner, Map.of("shortcuts", List.of())).status()).isEqualTo(200);
    Response empty = api.get(VIEW, owner);
    assertThat((Boolean) empty.json("$.configured")).isTrue();
    assertThat((List<Object>) empty.json("$.shortcuts")).isEmpty();

    api.put(SETTINGS, owner, Map.of("shortcuts", List.of(shortcut("STUDENT_NEW", null))));
    assertThat(api.delete(SETTINGS, owner).status()).isEqualTo(204);
    assertThat((Boolean) api.get(VIEW, owner).json("$.configured")).isFalse();
  }

  @Test
  @DisplayName("중복·형식 오류·개수 초과·긴 이름은 400")
  void validation() {
    assertThat(
            api.put(
                    SETTINGS,
                    owner,
                    Map.of(
                        "shortcuts",
                        List.of(shortcut("STUDENT_NEW", null), shortcut("STUDENT_NEW", null))))
                .status())
        .isEqualTo(400);
    assertThat(
            api.put(SETTINGS, owner, Map.of("shortcuts", List.of(shortcut("bad code", null))))
                .status())
        .isEqualTo(400);
    assertThat(
            api.put(SETTINGS, owner, Map.of("shortcuts", List.of(shortcut("A", "가".repeat(21)))))
                .status())
        .isEqualTo(400);
    List<Map<String, Object>> many =
        java.util.stream.IntStream.range(0, 13).mapToObj(i -> shortcut("S" + i, null)).toList();
    assertThat(api.put(SETTINGS, owner, Map.of("shortcuts", many)).status()).isEqualTo(400);
    assertThat((Boolean) api.get(VIEW, owner).json("$.configured")).isFalse();
  }

  private static Map<String, Object> shortcut(String code, String label) {
    Map<String, Object> m = new HashMap<>();
    m.put("code", code);
    m.put("label", label);
    return m;
  }
}
