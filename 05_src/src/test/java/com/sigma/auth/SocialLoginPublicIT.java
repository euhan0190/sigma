package com.sigma.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.context.WebApplicationContext;

/** 로그인 화면 간편 로그인 버튼: 전체 사용과 제공자별 '로그인 화면에 표시'를 모두 따른다. */
class SocialLoginPublicIT extends IntegrationTestSupport {

  private static final String PUBLIC = "/api/v1/public/social-login";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String admin;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
  }

  @AfterEach
  void restore() {
    save("kakao", false, null);
    api.put("/api/v1/platform/integrations/social/master", admin, Map.of("enabled", true));
  }

  private void save(String provider, boolean enabled, String secret) {
    Map<String, Object> body = new HashMap<>();
    body.put("enabled", enabled);
    body.put("clientId", "client-" + provider);
    body.put("clientSecret", secret);
    var r = api.put("/api/v1/platform/integrations/social/" + provider, admin, body);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
  }

  @Test
  @DisplayName("'로그인 화면에 표시'를 켠 제공자만 보이고, 전체 사용을 끄면 아무것도 보이지 않는다")
  void onlyEnabledProviders() {
    save("kakao", false, "secret-kakao-1234");
    var none = api.get(PUBLIC, null);
    assertThat(none.status()).isEqualTo(200);
    assertThat((Boolean) none.json("$.enabled")).isFalse();
    assertThat(none.<List<String>>json("$.providers")).isEmpty();

    save("kakao", true, null);
    var kakao = api.get(PUBLIC, null);
    assertThat((Boolean) kakao.json("$.enabled")).isTrue();
    assertThat(kakao.<List<String>>json("$.providers")).containsExactly("kakao");

    api.put("/api/v1/platform/integrations/social/master", admin, Map.of("enabled", false));
    var off = api.get(PUBLIC, null);
    assertThat((Boolean) off.json("$.enabled")).isFalse();
    assertThat(off.<List<String>>json("$.providers")).isEmpty();
  }
}
