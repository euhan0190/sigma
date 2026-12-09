package com.sigma.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학원 설정 > UI 관리: 저장·조회·검증·초기화 */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class UiSettingsIT extends IntegrationTestSupport {

  private static final String UI = "/api/v1/academy/settings/ui";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @AfterEach
  void reset() {
    if (api != null) {
      api.delete(UI, owner);
    }
  }

  private static Map<String, Object> settings() {
    Map<String, Object> m = new HashMap<>();
    m.put("layout", "MIXED");
    m.put("accent", "TEAL");
    m.put("defaultMode", "LIGHT");
    m.put("fontSize", "L");
    m.put("density", "COMPACT");
    m.put("radius", "SQUARE");
    m.put("animations", false);
    m.put("hiddenMenus", List.of("M-AC-03"));
    m.put("menuOrder", List.of("M-AC-06", "M-AC-01"));
    m.put("menuLabels", Map.of("M-AC-06", "수업·학습"));
    m.put("startPage", "/learning/today");
    return m;
  }

  @Test
  @DisplayName("처음엔 기본값(configured=false) → 저장하면 그대로 돌려준다 → 잘못된 값·설정 메뉴 숨기기는 400 → 초기화")
  void saveAndReset() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    api.delete(UI, owner);
    assertThat((Boolean) api.get(UI, owner).json("$.configured")).isFalse();

    var saved = api.put(UI, owner, settings());
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    var got = api.get(UI, owner);
    assertThat((Boolean) got.json("$.configured")).isTrue();
    assertThat((String) got.json("$.settings.layout")).isEqualTo("MIXED");
    assertThat((String) got.json("$.settings.accent")).isEqualTo("TEAL");
    assertThat((Boolean) got.json("$.settings.animations")).isFalse();
    assertThat((List<String>) got.json("$.settings.menuOrder"))
        .containsExactly("M-AC-06", "M-AC-01");
    assertThat((String) got.json("$.settings.menuLabels['M-AC-06']")).isEqualTo("수업·학습");

    Map<String, Object> bad = settings();
    bad.put("layout", "BOTTOM");
    assertThat(api.put(UI, owner, bad).status()).isEqualTo(400);
    Map<String, Object> hideSettings = settings();
    hideSettings.put("hiddenMenus", List.of("M-AC-11"));
    assertThat(api.put(UI, owner, hideSettings).status()).isEqualTo(400);
    Map<String, Object> badStart = settings();
    badStart.put("startPage", "https://evil.example");
    assertThat(api.put(UI, owner, badStart).status()).isEqualTo(400);

    assertThat(api.delete(UI, owner).status()).isEqualTo(204);
    assertThat((Boolean) api.get(UI, owner).json("$.configured")).isFalse();
  }
}
