package com.sigma.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.CapturingMailSender;
import com.sigma.support.IntegrationTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.context.WebApplicationContext;

/** 2단계 인증(OTP): 선택 등록, 로그인 2단계, 재사용 방지, 실패 잠금, 운영자 필수 (FR-CM-004). */
class MfaIT extends IntegrationTestSupport {

  private static final String PASSWORD = "secret-1234-ab";

  @Autowired WebApplicationContext context;
  @Autowired CapturingMailSender mail;
  @Autowired MfaService mfa;

  private ApiClient api;

  /** 테스트 시계: 기본은 고정, 코드마다 30초씩 넘겨 재사용 방지에 걸리지 않게 한다 */
  private long now;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    now = Instant.now().getEpochSecond();
    tick(0);
  }

  @AfterEach
  void restore() {
    mfa.setClock(Clock.systemUTC());
    mfa.setOperatorRequired(false);
    platformDb
        .jdbc()
        .sql(
            "update user_account set mfa_enabled = false, mfa_secret_enc = null, mfa_enabled_at = null, mfa_last_step = null, mfa_failed_count = 0, locked_until = null where login_id = 'admin'")
        .update();
  }

  private void tick(long seconds) {
    now += seconds;
    mfa.setClock(Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC));
  }

  private String code(String secret) {
    return Totp.code(secret, Totp.stepAt(now));
  }

  /** 가입하고 로그인 ID를 돌려준다 */
  private String signup() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String email = "mfa-" + suffix + "@test.example";
    var verification =
        api.post(
            "/api/v1/public/signup/verification",
            null,
            Map.of("channel", "EMAIL", "target", email));
    List<String> termIds =
        api.get("/api/v1/public/terms", null).json("$[?(@.required == true)].id");
    String loginId = "mfa" + suffix;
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
                PASSWORD,
                "name",
                "OTP원장",
                "email",
                email,
                "academy",
                Map.of("name", "OTP학원 " + suffix),
                "agreements",
                termIds.stream().map(id -> Map.of("termsId", id, "agreed", true)).toList()));
    assertThat(signup.status()).as(signup.body()).isEqualTo(201);
    return loginId;
  }

  private ApiClient.Response login(String loginId, String password) {
    return api.post("/api/v1/auth/login", null, Map.of("loginId", loginId, "password", password));
  }

  /** 등록 → 켜기까지 하고 비밀 키를 돌려준다 */
  private String enroll(String token) {
    var setup = api.post("/api/v1/auth/mfa/setup", token, null);
    assertThat(setup.status()).as(setup.body()).isEqualTo(200);
    String secret = setup.json("$.secret");
    assertThat((String) setup.json("$.otpauthUri")).startsWith("otpauth://totp/Sigma:");
    var enable = api.post("/api/v1/auth/mfa/enable", token, Map.of("code", code(secret)));
    assertThat(enable.status()).as(enable.body()).isEqualTo(204);
    tick(30);
    return secret;
  }

  @Test
  @DisplayName("원장이 OTP를 켜면 로그인 후 코드를 확인해야 학원에 들어갈 수 있다")
  void ownerOptInAndLoginSecondStep() {
    String loginId = signup();
    var first = login(loginId, PASSWORD);
    assertThat((Boolean) first.json("$.mfaRequired")).isFalse();
    String tenantId = first.json("$.tenants[0].tenantId");
    String access =
        api.post(
                "/api/v1/auth/tenant-session",
                (String) first.json("$.loginToken"),
                Map.of("tenantId", tenantId))
            .json("$.accessToken");

    // 틀린 코드로는 켜지지 않는다
    var setup = api.post("/api/v1/auth/mfa/setup", access, null);
    String secret = setup.json("$.secret");
    assertThat(api.post("/api/v1/auth/mfa/enable", access, Map.of("code", "000000")).status())
        .isIn(400);
    assertThat((Boolean) api.get("/api/v1/auth/mfa", access).json("$.enabled")).isFalse();
    assertThat(api.post("/api/v1/auth/mfa/enable", access, Map.of("code", code(secret))).status())
        .isEqualTo(204);
    assertThat((Boolean) api.get("/api/v1/auth/mfa", access).json("$.enabled")).isTrue();
    tick(30);

    var second = login(loginId, PASSWORD);
    assertThat((Boolean) second.json("$.mfaRequired")).isTrue();
    String pending = second.json("$.loginToken");
    var blocked = api.post("/api/v1/auth/tenant-session", pending, Map.of("tenantId", tenantId));
    assertThat(blocked.status()).isEqualTo(403);
    assertThat((String) blocked.json("$.code")).isEqualTo("MFA_REQUIRED");
    // OTP 확인 전에는 비밀 키를 다시 만들 수 없다
    assertThat(api.post("/api/v1/auth/mfa/setup", pending, null).status()).isEqualTo(403);

    assertThat(api.post("/api/v1/auth/mfa/verify", pending, Map.of("code", "123456")).status())
        .isEqualTo(400);
    var verified = api.post("/api/v1/auth/mfa/verify", pending, Map.of("code", code(secret)));
    assertThat(verified.status()).as(verified.body()).isEqualTo(200);
    String loginToken = verified.json("$.loginToken");
    var session = api.post("/api/v1/auth/tenant-session", loginToken, Map.of("tenantId", tenantId));
    assertThat(session.status()).isEqualTo(200);
    String access2 = session.json("$.accessToken");

    // 끄기: 로그인 토큰으로는 안 되고, 들어간 뒤 현재 코드로 끈다
    tick(30);
    assertThat(
            api.post("/api/v1/auth/mfa/disable", loginToken, Map.of("code", code(secret))).status())
        .isEqualTo(403);
    assertThat(api.post("/api/v1/auth/mfa/disable", access2, Map.of("code", code(secret))).status())
        .isEqualTo(204);
    assertThat((Boolean) login(loginId, PASSWORD).json("$.mfaRequired")).isFalse();
  }

  @Test
  @DisplayName("같은 코드는 한 번만 쓸 수 있고, 5번 틀리면 계정이 잠긴다")
  void replayAndLockout() {
    String loginId = signup();
    var first = login(loginId, PASSWORD);
    String access =
        api.post(
                "/api/v1/auth/tenant-session",
                (String) first.json("$.loginToken"),
                Map.of("tenantId", first.json("$.tenants[0].tenantId")))
            .json("$.accessToken");
    String secret = enroll(access);

    String pending = login(loginId, PASSWORD).json("$.loginToken");
    String c = code(secret);
    assertThat(api.post("/api/v1/auth/mfa/verify", pending, Map.of("code", c)).status())
        .isEqualTo(200);
    String pending2 = login(loginId, PASSWORD).json("$.loginToken");
    assertThat(api.post("/api/v1/auth/mfa/verify", pending2, Map.of("code", c)).status())
        .as("같은 30초 구간의 코드는 재사용할 수 없다")
        .isEqualTo(400);

    for (int i = 0; i < 3; i++) {
      assertThat(api.post("/api/v1/auth/mfa/verify", pending2, Map.of("code", "000000")).status())
          .isEqualTo(400);
    }
    // 재사용 1회 + 오답 3회 + 이번 = 5회
    assertThat(api.post("/api/v1/auth/mfa/verify", pending2, Map.of("code", "000000")).status())
        .isEqualTo(423);
    tick(30);
    assertThat(api.post("/api/v1/auth/mfa/verify", pending2, Map.of("code", code(secret))).status())
        .as("잠긴 동안에는 맞는 코드도 거부")
        .isEqualTo(423);
    assertThat(login(loginId, PASSWORD).status()).isEqualTo(423);
  }

  @Test
  @DisplayName("운영자는 OTP가 필수: 등록 전에는 운영 콘솔에 못 들어가고, 등록 후에는 끌 수 없다")
  void operatorMustEnroll() {
    mfa.setOperatorRequired(true);
    var login = login("admin", "test-admin-1234");
    assertThat((Boolean) login.json("$.mfaSetupRequired")).isTrue();
    String loginToken = login.json("$.loginToken");
    var denied = api.post("/api/v1/auth/tenant-session", loginToken, Map.of("platform", true));
    assertThat(denied.status()).isEqualTo(403);
    assertThat((String) denied.json("$.code")).isEqualTo("MFA_REQUIRED");
    // 로그인 토큰으로 OTP 상태를 볼 수 있다
    assertThat((Boolean) api.get("/api/v1/auth/mfa", loginToken).json("$.required")).isTrue();

    // 첫 로그인 토큰으로 바로 등록하고 들어간다
    String secret = enroll(loginToken);
    var session = api.post("/api/v1/auth/tenant-session", loginToken, Map.of("platform", true));
    assertThat(session.status()).as(session.body()).isEqualTo(200);
    String admin = session.json("$.accessToken");
    assertThat((Boolean) api.get("/api/v1/auth/mfa", admin).json("$.required")).isTrue();
    assertThat(api.post("/api/v1/auth/mfa/disable", admin, Map.of("code", code(secret))).status())
        .isEqualTo(409);

    // 다음 로그인부터는 코드 확인이 필요하다
    var next = login("admin", "test-admin-1234");
    assertThat((Boolean) next.json("$.mfaRequired")).isTrue();
    assertThat((Boolean) next.json("$.mfaSetupRequired")).isFalse();
    String verified =
        api.post(
                "/api/v1/auth/mfa/verify",
                (String) next.json("$.loginToken"),
                Map.of("code", code(secret)))
            .json("$.loginToken");
    assertThat(api.post("/api/v1/auth/tenant-session", verified, Map.of("platform", true)).status())
        .isEqualTo(200);
  }

  @Test
  @DisplayName("휴대폰을 잃어버린 사용자의 OTP는 최고 관리자가 사유를 남기고 해제한다")
  void superAdminResets() {
    String loginId = signup();
    var first = login(loginId, PASSWORD);
    String access =
        api.post(
                "/api/v1/auth/tenant-session",
                (String) first.json("$.loginToken"),
                Map.of("tenantId", first.json("$.tenants[0].tenantId")))
            .json("$.accessToken");
    enroll(access);
    assertThat((Boolean) login(loginId, PASSWORD).json("$.mfaRequired")).isTrue();

    assertThat(
            api.post(
                    "/api/v1/platform/mfa-reset", access, Map.of("loginId", loginId, "reason", "x"))
                .status())
        .as("학원 사용자는 부를 수 없다")
        .isEqualTo(403);
    String admin = api.loginToPlatform("admin", "test-admin-1234");
    var reset =
        api.post(
            "/api/v1/platform/mfa-reset",
            admin,
            Map.of("loginId", loginId, "reason", "전화로 가입 이메일·학원명 확인"));
    assertThat(reset.status()).as(reset.body()).isEqualTo(204);
    assertThat((Boolean) login(loginId, PASSWORD).json("$.mfaRequired")).isFalse();
    assertThat(
            platformDb
                .jdbc()
                .sql("select count(*) from audit_log where action = 'MFA_RESET'")
                .query(Long.class)
                .single())
        .isPositive();
  }

  @Test
  @DisplayName("TOTP는 RFC 6238 시험 벡터와 같은 값을 낸다")
  void rfc6238Vector() {
    // RFC 6238 부록 B: 키 "12345678901234567890", T=59 → 94287082 (8자리) → 6자리 287082
    String secret = Totp.base32Encode("12345678901234567890".getBytes());
    assertThat(Totp.code(secret, Totp.stepAt(59))).isEqualTo("287082");
    assertThat(Totp.code(secret, Totp.stepAt(1111111109))).isEqualTo("081804");
    assertThat(Totp.verify(secret, "287082", 59 + 30, null)).isPresent();
    assertThat(Totp.verify(secret, "287082", 59 + 90, null)).isEmpty();
    assertThat(Totp.verify(secret, "287082", 59, Totp.stepAt(59))).isEmpty();
  }
}
