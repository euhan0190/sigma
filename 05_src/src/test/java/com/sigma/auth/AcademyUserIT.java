package com.sigma.auth;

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

/** 강사·직원 > 사용자: 학원의 로그인 계정 목록, 잠금 해제, 비밀번호 초기화, 사용 중지. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class AcademyUserIT extends IntegrationTestSupport {

  private static final String USERS = "/api/v1/academy/users";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("직원 계정: 목록 → 잠금 해제 → 비밀번호 초기화 → 사용 중지·재개. 원장 계정은 바꿀 수 없다")
  void staffAccount() {
    String loginId = "usr" + UUID.randomUUID().toString().substring(0, 8);
    Response created =
        api.post(
            "/api/v1/academy/staff",
            owner,
            Map.of("name", "사용자테스트", "roleCode", "TEACHER", "loginId", loginId));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    String firstPassword = created.json("$.temporaryPassword");

    Response list = api.get(USERS, owner);
    assertThat(list.status()).as(list.body()).isEqualTo(200);
    List<Map<String, Object>> rows = list.json("$");
    Map<String, Object> row =
        rows.stream().filter(r -> id.equals(r.get("id"))).findFirst().orElseThrow();
    assertThat(row.get("kind")).isEqualTo("STAFF");
    assertThat(row.get("loginId")).isEqualTo(loginId);
    assertThat(row.get("editable")).isEqualTo(true);
    assertThat(row.get("hasPassword")).isEqualTo(true);
    Map<String, Object> me =
        rows.stream().filter(r -> "OWNER".equals(r.get("roleCode"))).findFirst().orElseThrow();
    assertThat(me.get("self")).isEqualTo(true);
    assertThat(me.get("editable")).isEqualTo(false);

    // 원장·본인 계정은 바꿀 수 없다
    assertThat(api.post(USERS + "/" + me.get("id") + "/password", owner, Map.of()).status())
        .isEqualTo(409);

    // 잠긴 계정 → 잠금 해제
    platformDb
        .jdbc()
        .sql(
            "update user_account set failed_login_count = 5, locked_until = now() + interval '30 minutes' where login_id = ?")
        .param(loginId)
        .update();
    assertThat(findRow(id).get("locked")).isEqualTo(true);
    assertThat(api.post(USERS + "/" + id + "/unlock", owner, Map.of()).status()).isEqualTo(200);
    assertThat(findRow(id).get("locked")).isEqualTo(false);

    // 비밀번호 초기화: 예전 비밀번호는 안 되고 임시 비밀번호로 로그인된다
    Response reset = api.post(USERS + "/" + id + "/password", owner, Map.of());
    assertThat(reset.status()).as(reset.body()).isEqualTo(200);
    String temp = reset.json("$.temporaryPassword");
    assertThat(temp).hasSize(10);
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", loginId, "password", firstPassword))
                .status())
        .isEqualTo(401);
    api.loginToTenant(loginId, temp);

    // 사용 중지 → 다시 사용
    assertThat(api.put(USERS + "/" + id + "/status", owner, Map.of("status", "DISABLED")).status())
        .isEqualTo(200);
    assertThat(findRow(id).get("status")).isEqualTo("DISABLED");
    assertThat(api.put(USERS + "/" + id + "/status", owner, Map.of("status", "ACTIVE")).status())
        .isEqualTo(200);
    assertThat(findRow(id).get("status")).isEqualTo("ACTIVE");
  }

  @Test
  @DisplayName("학부모 계정: 보호자 선택 → 추가 → 수정 → 비밀번호 직접 입력 → 삭제(보호자 정보는 남고 다시 만들 수 있다)")
  void guardianAccount() {
    String phone =
        "010-7"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    Response student =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of(
                "name", "사용자자녀" + UUID.randomUUID().toString().substring(0, 6),
                "guardian", Map.of("name", "사용자보호자", "phone", phone),
                "tuitions", List.of()));
    assertThat(student.status()).as(student.body()).isEqualTo(201);
    String studentId = student.json("$.id");
    String guardianId =
        api.get("/api/v1/academy/students/" + studentId + "/detail", owner)
            .json("$.student.guardians[0].id");
    List<Map<String, Object>> candidates = api.get(USERS + "/guardian-candidates", owner).json("$");
    assertThat(candidates).anyMatch(c -> guardianId.equals(c.get("id")));

    String loginId = "par" + UUID.randomUUID().toString().substring(0, 8);
    Response created =
        api.post(
            USERS + "/guardians",
            owner,
            Map.of("guardianId", guardianId, "loginId", loginId, "password", "", "email", ""));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    String temp = created.json("$.temporaryPassword");
    api.loginToTenant(loginId, temp);
    // 같은 보호자에게 또 만들 수 없다
    assertThat(
            api.post(
                    USERS + "/guardians",
                    owner,
                    Map.of("guardianId", guardianId, "loginId", loginId + "x"))
                .status())
        .isEqualTo(409);

    Map<String, Object> row = findRow(id);
    assertThat(row.get("kind")).isEqualTo("GUARDIAN");
    assertThat((String) row.get("related")).startsWith("사용자자녀");
    assertThat(row.get("editable")).isEqualTo(true);

    // 정보 수정: 이름·아이디·이메일
    String newLogin = loginId + "n";
    Response updated =
        api.put(
            USERS + "/" + id,
            owner,
            Map.of("name", "바뀐보호자", "loginId", newLogin, "email", newLogin + "@example.com"));
    assertThat(updated.status()).as(updated.body()).isEqualTo(200);
    row = findRow(id);
    assertThat(row.get("name")).isEqualTo("바뀐보호자");
    assertThat(row.get("loginId")).isEqualTo(newLogin);

    // 비밀번호 직접 입력: 규칙 위반 400, 맞으면 새 비밀번호로 로그인
    assertThat(
            api.post(USERS + "/" + id + "/password", owner, Map.of("newPassword", "short"))
                .status())
        .isEqualTo(400);
    Response typed =
        api.post(USERS + "/" + id + "/password", owner, Map.of("newPassword", "guardian-pass-77"));
    assertThat(typed.status()).as(typed.body()).isEqualTo(200);
    assertThat((String) typed.json("$.temporaryPassword")).isNull();
    api.loginToTenant(newLogin, "guardian-pass-77");

    // 삭제: 목록에서 빠지고, 보호자는 다시 후보가 된다
    assertThat(api.delete(USERS + "/" + id, owner).status()).isEqualTo(204);
    List<Map<String, Object>> rows = api.get(USERS, owner).json("$");
    assertThat(rows).noneMatch(r -> id.equals(r.get("id")));
    candidates = api.get(USERS + "/guardian-candidates", owner).json("$");
    assertThat(candidates).anyMatch(c -> guardianId.equals(c.get("id")));
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", newLogin, "password", "guardian-pass-77"))
                .status())
        .isEqualTo(401);
  }

  @Test
  @DisplayName("간편 로그인 연결 해제: 직원 계정의 연결을 끊고, 로그인 수단이 사라지면 막는다. 원장은 본인 연결을 끊을 수 있다")
  void unlinkSocial() {
    String loginId = "sso" + UUID.randomUUID().toString().substring(0, 8);
    Response created =
        api.post(
            "/api/v1/academy/staff",
            owner,
            Map.of("name", "간편로그인테스트", "roleCode", "TEACHER", "loginId", loginId));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    UUID userId =
        platformDb
            .jdbc()
            .sql("select id from user_account where login_id = ?")
            .param(loginId)
            .query(UUID.class)
            .single();
    link(userId, "NAVER");
    link(userId, "KAKAO");
    assertThat((List<String>) findRow(id).get("socialProviders"))
        .containsExactlyInAnyOrder("NAVER", "KAKAO");

    Response unlinked = api.delete(USERS + "/" + id + "/social/naver", owner);
    assertThat(unlinked.status()).as(unlinked.body()).isEqualTo(204);
    assertThat((List<String>) findRow(id).get("socialProviders")).containsExactly("KAKAO");
    assertThat(api.delete(USERS + "/" + id + "/social/naver", owner).status()).isEqualTo(404);
    assertThat(api.delete(USERS + "/" + id + "/social/line", owner).status()).isEqualTo(404);

    // 비밀번호가 없으면 마지막 간편 로그인은 끊을 수 없다
    platformDb
        .jdbc()
        .sql("update user_account set password_hash = null where id = ?")
        .param(userId)
        .update();
    assertThat(api.delete(USERS + "/" + id + "/social/kakao", owner).status()).isEqualTo(409);

    // 원장 본인 연결
    Map<String, Object> me =
        ((List<Map<String, Object>>) api.get(USERS, owner).json("$"))
            .stream().filter(r -> Boolean.TRUE.equals(r.get("self"))).findFirst().orElseThrow();
    UUID ownerUserId =
        platformDb
            .jdbc()
            .sql("select id from user_account where login_id = 'owner'")
            .query(UUID.class)
            .single();
    platformDb
        .jdbc()
        .sql("delete from user_social_account where user_id = ? and provider = 'GOOGLE'")
        .param(ownerUserId)
        .update();
    link(ownerUserId, "GOOGLE");
    assertThat(api.delete(USERS + "/" + me.get("id") + "/social/google", owner).status())
        .isEqualTo(204);
  }

  private void link(UUID userId, String provider) {
    platformDb
        .jdbc()
        .sql(
            "insert into user_social_account (user_id, provider, provider_user_id) values (?, ?, ?)")
        .params(userId, provider, provider.toLowerCase() + "-" + UUID.randomUUID())
        .update();
  }

  private Map<String, Object> findRow(String id) {
    List<Map<String, Object>> rows = api.get(USERS, owner).json("$");
    return rows.stream().filter(r -> id.equals(r.get("id"))).findFirst().orElseThrow();
  }
}
