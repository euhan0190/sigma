package com.sigma.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

import com.sigma.shared.security.AccountWithdrawal;
import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import jakarta.servlet.http.Cookie;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.context.WebApplicationContext;

/** 네이버 간편 로그인: 시작 → 콜백 → 처음이면 아이디로 연결 → 다음부터 바로 로그인 → 연결 해제. 운영자는 쓸 수 없다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class SocialLoginFlowIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;
  @MockitoSpyBean SocialOAuthClient client;
  @Autowired AccountWithdrawal withdrawal;

  private ApiClient api;
  private String admin;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    save("naver", true);
    save("google", true);
    save("kakao", true);
  }

  /** 다른 테스트(공개 제공자 목록)에 영향이 없도록 네이버를 다시 끈다 */
  @AfterEach
  void restore() {
    save("naver", false);
    save("google", false);
    save("kakao", false);
  }

  private void save(String provider, boolean enabled) {
    Map<String, Object> body = new HashMap<>();
    body.put("enabled", enabled);
    body.put("clientId", "client-" + provider);
    body.put("clientSecret", "secret-" + provider + "-1234");
    Response r = api.put("/api/v1/platform/integrations/social/" + provider, admin, body);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
  }

  @Test
  @DisplayName("처음 쓰는 네이버 계정은 아이디·비밀번호로 연결하고, 다음부터는 바로 로그인한다")
  void firstLinkThenLogin() {
    String naverId = "naver-" + UUID.randomUUID();
    doReturn(new SocialOAuthClient.Profile(naverId, "네이버사용자", "user@naver.test", null))
        .when(client)
        .profile(eq("NAVER"), anyString(), anyString(), anyString(), eq("code-1"), anyString());

    // 1. 처음: 연결이 필요하다
    Cookie result = callback("code-1");
    Response first = api.post("/api/v1/auth/social/complete", null, Map.of(), result);
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    assertThat((Boolean) first.json("$.linkRequired")).isTrue();
    assertThat((String) first.json("$.email")).isEqualTo("user@naver.test");

    // 틀린 비밀번호로는 연결되지 않는다
    assertThat(
            api.post(
                    "/api/v1/auth/social/link",
                    null,
                    Map.of("loginId", "owner", "password", "wrong-pass-1"),
                    result)
                .status())
        .isEqualTo(401);
    Response linked =
        api.post(
            "/api/v1/auth/social/link",
            null,
            Map.of("loginId", "owner", "password", "owner123!"),
            result);
    assertThat(linked.status()).as(linked.body()).isEqualTo(200);
    assertThat((String) linked.json("$.loginToken")).isNotBlank();
    assertThat(linked.<List<Object>>json("$.tenants")).isNotEmpty();

    // 2. 다음부터: 바로 로그인 응답
    Cookie again = callback("code-1");
    Response second = api.post("/api/v1/auth/social/complete", null, Map.of(), again);
    assertThat(second.status()).as(second.body()).isEqualTo(200);
    assertThat((Boolean) second.json("$.linkRequired")).isFalse();
    String loginToken = second.json("$.login.loginToken");
    List<String> tenants = second.json("$.login.tenants[*].tenantId");
    Response session =
        api.post("/api/v1/auth/tenant-session", loginToken, Map.of("tenantId", tenants.get(0)));
    assertThat(session.status()).as(session.body()).isEqualTo(200);
    String access = session.json("$.accessToken");

    // 사용자 화면에 로그인 수단으로 보인다
    List<Map<String, Object>> users = api.get("/api/v1/academy/users", access).json("$");
    Map<String, Object> owner =
        users.stream().filter(u -> "OWNER".equals(u.get("roleCode"))).findFirst().orElseThrow();
    assertThat((List<String>) owner.get("socialProviders")).contains("NAVER");

    // 3. 내 정보: 연결 목록 → 해제 → 다시 연결이 필요하다
    List<Map<String, Object>> mine = api.get("/api/v1/auth/social-accounts", access).json("$");
    assertThat(mine).anyMatch(m -> "NAVER".equals(m.get("provider")));
    assertThat(api.delete("/api/v1/auth/social-accounts/naver", access).status()).isEqualTo(204);
    Response afterUnlink =
        api.post("/api/v1/auth/social/complete", null, Map.of(), callback("code-1"));
    assertThat((Boolean) afterUnlink.json("$.linkRequired")).isTrue();
  }

  @Test
  @DisplayName("Google 계정도 같은 흐름으로 연결하고, 다음부터 바로 로그인한다")
  void google() {
    String googleId = "google-" + UUID.randomUUID();
    doReturn(new SocialOAuthClient.Profile(googleId, "구글사용자", "user@gmail.test", null))
        .when(client)
        .profile(
            eq("GOOGLE"),
            anyString(),
            anyString(),
            endsWith("/api/v1/auth/oauth2/google/callback"),
            eq("g-code-1"),
            anyString());
    Response start = api.get("/api/v1/auth/oauth2/google", null);
    assertThat(start.raw().getHeader("Location"))
        .contains("scope=openid+email+profile")
        .contains("client_id=client-google");

    Cookie result = callback("google", "https://accounts.google.com/o/oauth2/v2/auth", "g-code-1");
    Response first = api.post("/api/v1/auth/social/complete", null, Map.of(), result);
    assertThat((Boolean) first.json("$.linkRequired")).isTrue();
    assertThat((String) first.json("$.provider")).isEqualTo("google");
    platformDb
        .jdbc()
        .sql(
            "delete from user_social_account where provider = 'GOOGLE' and user_id = (select id from user_account where login_id = 'owner')")
        .update();
    Response linked =
        api.post(
            "/api/v1/auth/social/link",
            null,
            Map.of("loginId", "owner", "password", "owner123!"),
            result);
    assertThat(linked.status()).as(linked.body()).isEqualTo(200);

    Response again =
        api.post(
            "/api/v1/auth/social/complete",
            null,
            Map.of(),
            callback("google", "https://accounts.google.com/o/oauth2/v2/auth", "g-code-1"));
    assertThat((Boolean) again.json("$.linkRequired")).isFalse();
    assertThat((String) again.json("$.login.loginToken")).isNotBlank();
    platformDb
        .jdbc()
        .sql("delete from user_social_account where provider = 'GOOGLE' and provider_user_id = ?")
        .params(googleId)
        .update();
  }

  @Test
  @DisplayName("카카오 계정도 같은 흐름으로 연결하고, 다음부터 바로 로그인한다")
  void kakao() {
    String kakaoId = String.valueOf(System.nanoTime());
    doReturn(new SocialOAuthClient.Profile(kakaoId, "카카오사용자", null, null))
        .when(client)
        .profile(
            eq("KAKAO"),
            anyString(),
            anyString(),
            endsWith("/api/v1/auth/oauth2/kakao/callback"),
            eq("k-code-1"),
            anyString());
    Response start = api.get("/api/v1/auth/oauth2/kakao", null);
    assertThat(start.raw().getHeader("Location")).contains("client_id=client-kakao");

    String authorize = "https://kauth.kakao.com/oauth/authorize";
    Cookie result = callback("kakao", authorize, "k-code-1");
    Response first = api.post("/api/v1/auth/social/complete", null, Map.of(), result);
    assertThat((Boolean) first.json("$.linkRequired")).isTrue();
    assertThat((String) first.json("$.provider")).isEqualTo("kakao");
    platformDb
        .jdbc()
        .sql(
            "delete from user_social_account where provider = 'KAKAO' and user_id = (select id from user_account where login_id = 'owner')")
        .update();
    Response linked =
        api.post(
            "/api/v1/auth/social/link",
            null,
            Map.of("loginId", "owner", "password", "owner123!"),
            result);
    assertThat(linked.status()).as(linked.body()).isEqualTo(200);

    Response again =
        api.post(
            "/api/v1/auth/social/complete",
            null,
            Map.of(),
            callback("kakao", authorize, "k-code-1"));
    assertThat((Boolean) again.json("$.linkRequired")).isFalse();
    platformDb
        .jdbc()
        .sql("delete from user_social_account where provider = 'KAKAO' and provider_user_id = ?")
        .params(kakaoId)
        .update();
  }

  @Test
  @DisplayName("state가 다르거나 결과 쿠키가 없으면 로그인되지 않는다. 운영자 계정은 연결할 수 없다")
  void rejects() {
    doReturn(new SocialOAuthClient.Profile("naver-" + UUID.randomUUID(), "운영", null, null))
        .when(client)
        .profile(eq("NAVER"), anyString(), anyString(), anyString(), eq("code-2"), anyString());
    Response start = api.get("/api/v1/auth/oauth2/naver", null);
    Response forged =
        api.get(
            "/api/v1/auth/oauth2/naver/callback?code=code-2&state=forged",
            null,
            start.cookie("sigma_oauth_state"));
    assertThat(forged.status()).isEqualTo(302);
    assertThat(forged.raw().getHeader("Location")).contains("error=");
    assertThat(forged.cookie(SocialLoginController.RESULT_COOKIE)).isNull();

    assertThat(api.post("/api/v1/auth/social/complete", null, Map.of()).status()).isEqualTo(401);

    Response op =
        api.post(
            "/api/v1/auth/social/link",
            null,
            Map.of("loginId", "admin", "password", "test-admin-1234"),
            callback("code-2"));
    assertThat(op.status()).isEqualTo(403);
  }

  @Test
  @DisplayName("삭제(탈퇴)된 사용자에 연결돼 있던 네이버 계정은 다른 아이디에 다시 연결할 수 있다")
  void relinkAfterWithdrawal() {
    // 탈퇴하면 연결도 지워진다
    UUID gone = newUserWithNaver("naver-" + UUID.randomUUID());
    assertThat(withdrawal.withdrawIfUnused(gone)).isTrue();
    assertThat(naverLinks(gone)).isZero();

    // 이미 탈퇴 상태로 남아 있던 연결(배포 전 데이터)은 연결할 때 정리된다
    String naverId = "naver-" + UUID.randomUUID();
    UUID stale = newUserWithNaver(naverId);
    platformDb
        .jdbc()
        .sql("update user_account set status = 'WITHDRAWN', login_id = null where id = ?")
        .params(stale)
        .update();
    doReturn(new SocialOAuthClient.Profile(naverId, "네이버사용자", null, null))
        .when(client)
        .profile(eq("NAVER"), anyString(), anyString(), anyString(), eq("code-3"), anyString());
    Cookie result = callback("code-3");
    Response first = api.post("/api/v1/auth/social/complete", null, Map.of(), result);
    assertThat((Boolean) first.json("$.linkRequired")).isTrue();
    platformDb
        .jdbc()
        .sql(
            "delete from user_social_account where provider = 'NAVER' and user_id = (select id from user_account where login_id = 'owner')")
        .update();
    Response linked =
        api.post(
            "/api/v1/auth/social/link",
            null,
            Map.of("loginId", "owner", "password", "owner123!"),
            result);
    assertThat(linked.status()).as(linked.body()).isEqualTo(200);
    assertThat(naverLinks(stale)).isZero();
    platformDb
        .jdbc()
        .sql("delete from user_social_account where provider = 'NAVER' and provider_user_id = ?")
        .params(naverId)
        .update();
  }

  private UUID newUserWithNaver(String naverId) {
    UUID id =
        platformDb
            .jdbc()
            .sql("insert into user_account (login_id, name) values (?, ?) returning id")
            .params("gone-" + UUID.randomUUID(), "삭제될 사용자")
            .query(UUID.class)
            .single();
    platformDb
        .jdbc()
        .sql(
            "insert into user_social_account (user_id, provider, provider_user_id) values (?, 'NAVER', ?)")
        .params(id, naverId)
        .update();
    return id;
  }

  private int naverLinks(UUID userId) {
    return platformDb
        .jdbc()
        .sql("select count(*) from user_social_account where user_id = ?")
        .params(userId)
        .query(Integer.class)
        .single();
  }

  /** 시작 → (제공자 동의) → 콜백. 콜백이 남긴 결과 쿠키를 돌려준다 */
  private Cookie callback(String code) {
    return callback("naver", "https://nid.naver.com/oauth2.0/authorize", code);
  }

  private Cookie callback(String provider, String authorizeUrl, String code) {
    Response start = api.get("/api/v1/auth/oauth2/" + provider, null);
    assertThat(start.status()).isEqualTo(302);
    assertThat(start.raw().getHeader("Location")).startsWith(authorizeUrl);
    Cookie state = start.cookie("sigma_oauth_state");
    assertThat(state).isNotNull();
    Response back =
        api.get(
            "/api/v1/auth/oauth2/"
                + provider
                + "/callback?code="
                + code
                + "&state="
                + state.getValue(),
            null,
            state);
    assertThat(back.status()).isEqualTo(302);
    assertThat(back.raw().getHeader("Location"))
        .doesNotContain("error=")
        .contains("/app/#/login?social=" + provider);
    Cookie result = back.cookie(SocialLoginController.RESULT_COOKIE);
    assertThat(result).isNotNull();
    return result;
  }
}
