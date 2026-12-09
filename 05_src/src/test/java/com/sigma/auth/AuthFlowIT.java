package com.sigma.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.CapturingMailSender;
import com.sigma.support.IntegrationTestSupport;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.context.WebApplicationContext;

/** 가입 → 로그인 → 학원 선택 → 토큰 갱신·재사용 탐지 → 잠금 (FR-CM-001·002·007, NFR-SEC-008). */
class AuthFlowIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;
  @Autowired CapturingMailSender mail;

  private ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
  }

  private record Signed(String accessToken, Cookie refresh, String loginId) {}

  private Signed signup() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String email = "owner-" + suffix + "@test.example";
    var verification =
        api.post(
            "/api/v1/public/signup/verification",
            null,
            Map.of("channel", "EMAIL", "target", email));
    assertThat(verification.status()).isEqualTo(202);
    List<String> termIds =
        api.get("/api/v1/public/terms", null).json("$[?(@.required == true)].id");
    String loginId = "owner" + suffix;
    var signup =
        api.post(
            "/api/v1/public/signup",
            null,
            Map.of(
                "verificationId",
                verification.json("$.verificationId"),
                "verificationCode",
                mail.lastCodeFor(email),
                "loginId",
                loginId,
                "password",
                "secret-1234-ab",
                "name",
                "테스트원장",
                "email",
                email,
                "phone",
                "010-1111-2222",
                "academy",
                Map.of("name", "테스트학원 " + suffix),
                "agreements",
                termIds.stream().map(id -> Map.of("termsId", id, "agreed", true)).toList()));
    assertThat(signup.status()).as(signup.body()).isEqualTo(201);
    return new Signed(signup.json("$.accessToken"), signup.cookie("sigma_rt"), loginId);
  }

  @Test
  @DisplayName("이메일 인증 → 가입하면 학원이 체험 상태로 열리고 원장 권한으로 바로 로그인된다")
  void signupCreatesTrialAcademy() {
    Signed s = signup();
    assertThat(s.refresh()).isNotNull();
    assertThat(s.refresh().isHttpOnly()).isTrue();

    var me = api.get("/api/v1/auth/me", s.accessToken());
    assertThat(me.status()).isEqualTo(200);
    assertThat((String) me.json("$.tenant.status")).isEqualTo("TRIAL");
    assertThat((String) me.json("$.tenant.planCode")).isEqualTo("STANDARD");
    assertThat((String) me.json("$.member.roleCode")).isEqualTo("OWNER");
    assertThat((List<String>) me.json("$.permissions"))
        .contains("MESSAGE_SEND", "STUDENT_WRITE", "SUBSCRIPTION_MANAGE");
    assertThat((List<String>) me.json("$.tenant.features"))
        .contains("STUDENT_LIMIT", "CONSULTATION");
    long points =
        platformDb
            .jdbc()
            .sql(
                "select balance_after from message_point_ledger l join tenant t on t.id = l.tenant_id where t.name like '테스트학원%' order by l.created_at desc limit 1")
            .query(Long.class)
            .single();
    assertThat(points).isEqualTo(AcademyProvisioner.TRIAL_MESSAGE_POINTS);
  }

  @Test
  @DisplayName("인증번호가 틀리거나 필수 약관에 동의하지 않으면 가입되지 않는다")
  void signupValidations() {
    var verification =
        api.post(
            "/api/v1/public/signup/verification",
            null,
            Map.of("channel", "EMAIL", "target", "x@test.example"));
    var wrongCode =
        api.post(
            "/api/v1/public/signup",
            null,
            Map.of(
                "verificationId",
                verification.json("$.verificationId"),
                "verificationCode",
                "000000",
                "loginId",
                "nobody1",
                "password",
                "secret-1234-ab",
                "name",
                "x",
                "academy",
                Map.of("name", "x"),
                "agreements",
                List.of(Map.of("termsId", UUID.randomUUID(), "agreed", true))));
    assertThat(wrongCode.status()).isEqualTo(400);
    assertThat((String) wrongCode.json("$.code")).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  @DisplayName("로그인 → 학원 선택. 로그인 토큰만으로는 학원 API를 쓸 수 없다")
  void loginAndSelectTenant() {
    Signed s = signup();
    var login =
        api.post(
            "/api/v1/auth/login",
            null,
            Map.of("loginId", s.loginId(), "password", "secret-1234-ab"));
    assertThat(login.status()).isEqualTo(200);
    String loginToken = login.json("$.loginToken");
    assertThat(api.get("/api/v1/academy/students", loginToken).status()).isEqualTo(403);
    assertThat(api.get("/api/v1/auth/me", loginToken).status()).isEqualTo(403);

    String tenantId = login.json("$.tenants[0].tenantId");
    var session = api.post("/api/v1/auth/tenant-session", loginToken, Map.of("tenantId", tenantId));
    assertThat(session.status()).isEqualTo(200);
    assertThat(api.get("/api/v1/academy/students", (String) session.json("$.accessToken")).status())
        .isEqualTo(200);

    // 소속되지 않은 학원은 선택할 수 없다
    assertThat(
            api.post(
                    "/api/v1/auth/tenant-session",
                    loginToken,
                    Map.of("tenantId", UUID.randomUUID().toString()))
                .status())
        .isEqualTo(403);
    // 운영자가 아니면 운영 콘솔 세션을 만들 수 없다
    assertThat(
            api.post("/api/v1/auth/tenant-session", loginToken, Map.of("platform", true)).status())
        .isEqualTo(403);
  }

  @Test
  @DisplayName("Refresh 토큰은 쓸 때마다 바뀌고, 이미 쓴 토큰을 다시 쓰면 같은 로그인의 토큰이 모두 무효가 된다")
  void refreshRotationAndReuseDetection() {
    Signed s = signup();
    var first = api.post("/api/v1/auth/token/refresh", null, null, s.refresh());
    assertThat(first.status()).isEqualTo(200);
    Cookie rotated = first.cookie("sigma_rt");
    assertThat(rotated.getValue()).isNotEqualTo(s.refresh().getValue());

    var reuse = api.post("/api/v1/auth/token/refresh", null, null, s.refresh());
    assertThat(reuse.status()).isEqualTo(401);
    // 재사용이 탐지되면 새로 받은 토큰도 폐기된다
    assertThat(api.post("/api/v1/auth/token/refresh", null, null, rotated).status()).isEqualTo(401);
  }

  @Test
  @DisplayName("비밀번호 변경: 현재 비밀번호를 확인하고, 다른 기기 로그인은 끊고 지금 로그인은 유지한다")
  void changePassword() {
    Signed s = signup();
    // 다른 기기에서 로그인한 세션
    var login =
        api.post(
            "/api/v1/auth/login",
            null,
            Map.of("loginId", s.loginId(), "password", "secret-1234-ab"));
    var other =
        api.post(
            "/api/v1/auth/tenant-session",
            (String) login.json("$.loginToken"),
            Map.of("tenantId", login.json("$.tenants[0].tenantId")));
    Cookie otherDevice = other.cookie("sigma_rt");

    String path = "/api/v1/auth/password";
    assertThat(
            api.post(
                    path,
                    s.accessToken(),
                    Map.of("currentPassword", "wrong-pass-1", "newPassword", "new-pass-5678"),
                    s.refresh())
                .status())
        .isEqualTo(400);
    assertThat(
            api.post(
                    path,
                    s.accessToken(),
                    Map.of("currentPassword", "secret-1234-ab", "newPassword", "onlyletters"),
                    s.refresh())
                .status())
        .isEqualTo(400);
    assertThat(
            api.post(
                    path,
                    null,
                    Map.of("currentPassword", "secret-1234-ab", "newPassword", "new-pass-5678"))
                .status())
        .isEqualTo(401);
    var changed =
        api.post(
            path,
            s.accessToken(),
            Map.of("currentPassword", "secret-1234-ab", "newPassword", "new-pass-5678"),
            s.refresh());
    assertThat(changed.status()).as(changed.body()).isEqualTo(204);

    assertThat(api.post("/api/v1/auth/token/refresh", null, null, otherDevice).status())
        .isEqualTo(401);
    assertThat(api.post("/api/v1/auth/token/refresh", null, null, s.refresh()).status())
        .isEqualTo(200);
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", s.loginId(), "password", "secret-1234-ab"))
                .status())
        .isEqualTo(401);
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", s.loginId(), "password", "new-pass-5678"))
                .status())
        .isEqualTo(200);
  }

  @Test
  @DisplayName("비밀번호를 5번 틀리면 계정이 잠기고 맞는 비밀번호로도 로그인할 수 없다")
  void lockAfterFiveFailures() {
    Signed s = signup();
    for (int i = 0; i < 4; i++) {
      assertThat(
              api.post(
                      "/api/v1/auth/login",
                      null,
                      Map.of("loginId", s.loginId(), "password", "wrong-pass-1"))
                  .status())
          .isEqualTo(401);
    }
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", s.loginId(), "password", "wrong-pass-1"))
                .status())
        .isEqualTo(423);
    var locked =
        api.post(
            "/api/v1/auth/login",
            null,
            Map.of("loginId", s.loginId(), "password", "secret-1234-ab"));
    assertThat(locked.status()).isEqualTo(423);
    assertThat((String) locked.json("$.code")).isEqualTo("ACCOUNT_LOCKED");
  }

  @Test
  @DisplayName("최고 관리자는 운영 콘솔 세션으로 연동 설정에 접근하고, 학원 원장은 접근할 수 없다")
  void platformAccess() {
    String admin = api.loginToPlatform("admin", "test-admin-1234");
    assertThat(api.get("/api/v1/platform/integrations/messaging", admin).status()).isEqualTo(200);
    assertThat((String) api.get("/api/v1/auth/me", admin).json("$.operatorRole"))
        .isEqualTo("SUPER_ADMIN");

    Signed s = signup();
    assertThat(api.get("/api/v1/platform/integrations/messaging", s.accessToken()).status())
        .isEqualTo(403);
  }

  @Test
  @DisplayName("인증 실패 응답도 Problem Details 형식이고 보안 헤더가 붙는다")
  void securityResponses() {
    var anonymous = api.get("/api/v1/academy/students", null);
    assertThat(anonymous.status()).isEqualTo(401);
    assertThat((String) anonymous.json("$.code")).isEqualTo("UNAUTHENTICATED");
    assertThat(anonymous.raw().getHeader("Content-Security-Policy")).contains("default-src 'self'");
    assertThat(anonymous.raw().getHeader("X-Frame-Options")).isEqualTo("DENY");
  }
}
