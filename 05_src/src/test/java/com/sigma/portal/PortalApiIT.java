package com.sigma.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학부모 포털: 직원 초대 → 보호자 가입 → 로그인 → 자녀 조회(SELF 범위). */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class PortalApiIT extends IntegrationTestSupport {

  private static final String STUDENTS = "/api/v1/academy/students";

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String owner;
  private Academy demo;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    demo =
        platformDb
            .jdbc()
            .sql(
                """
                select m.tenant_id, b.id from tenant_member m
                  join user_account u on u.id = m.user_id
                  join branch b on b.tenant_id = m.tenant_id and b.is_default
                 where u.login_id = 'owner'
                """)
            .query((rs, i) -> new Academy(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
            .single();
  }

  /** 초대 문자를 큐에서 비워 다른 테스트의 포인트 계산에 영향을 주지 않게 한다 */
  @AfterEach
  void drainQueue() {
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  @Test
  @DisplayName("초대 → 가입 → 로그인하면 내 자녀만 보이고, 다른 집 자녀는 404")
  void inviteJoinAndReadOwnChildren() {
    UUID cg = testData().classGroup(demo, "포털반-" + suffix(), 250_000);
    // 다른 테스트(010-0000-xxxx)와 겹치면 같은 보호자로 묶이므로 넓은 번호대를 쓴다
    String phone =
        "010-7"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    String child = createStudent("포털자녀" + suffix(), phone, cg);
    String other = createStudent("남의자녀" + suffix(), "010-0000-0001", null);
    String guardianId =
        api.get(STUDENTS + "/" + child + "/detail", owner).json("$.student.guardians[0].id");

    Response invite =
        api.post(
            STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite",
            owner,
            Map.of());
    assertThat(invite.status()).as(invite.body()).isEqualTo(200);
    String link = invite.json("$.link");
    String token = link.substring(link.indexOf("token=") + 6);
    assertThat((String) invite.json("$.token")).isEqualTo(token);

    // 만들기만 하고 보내지 않는다 → 팝업에서 문자로 보내기. 코드가 맞지 않으면 보내지 않는다
    String send = STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite/send";
    Response sms =
        api.post(
            send, owner, Map.of("channel", "SMS", "token", token, "code", invite.json("$.code")));
    assertThat(sms.status()).as(sms.body()).isEqualTo(200);
    assertThat(
            api.post(send, owner, Map.of("channel", "SMS", "token", token, "code", "XXXX-XXXX"))
                .status())
        .isEqualTo(409);
    assertThat(
            api.post(
                    send,
                    owner,
                    Map.of("channel", "EMAIL", "token", token, "code", invite.json("$.code")))
                .status())
        .isEqualTo(400);

    Response view = api.get("/api/v1/public/portal-invitations/" + token, null);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((List<String>) view.json("$.children")).hasSize(1);
    assertThat((String) view.json("$.phoneMasked")).endsWith(phone.substring(phone.length() - 4));

    String loginId = "parent" + suffix().substring(0, 6);
    Map<String, Object> wrong =
        Map.of("phoneLast4", "9999", "loginId", loginId, "password", "parent-pass-1234");
    assertThat(
            api.post("/api/v1/public/portal-invitations/" + token + "/accept", null, wrong)
                .status())
        .isEqualTo(400);
    Map<String, Object> ok =
        Map.of(
            "phoneLast4",
            phone.substring(phone.length() - 4),
            "loginId",
            loginId,
            "password",
            "parent-pass-1234");
    Response accepted =
        api.post("/api/v1/public/portal-invitations/" + token + "/accept", null, ok);
    assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
    // 한 번 쓴 링크는 다시 쓸 수 없고, 가입한 보호자는 다시 초대할 수 없다
    assertThat(
            api.post("/api/v1/public/portal-invitations/" + token + "/accept", null, ok).status())
        .isEqualTo(409);
    assertThat(
            api.post(
                    STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite",
                    owner,
                    Map.of())
                .status())
        .isEqualTo(409);

    String parent = api.loginToTenant(loginId, "parent-pass-1234");
    Response children = api.get("/api/v1/portal/children", parent);
    assertThat(children.status()).as(children.body()).isEqualTo(200);
    assertThat((List<String>) children.json("$[*].id")).containsExactly(child);
    assertThat((List<String>) children.json("$[0].classes")).hasSize(1);

    assertThat(api.get("/api/v1/portal/children/" + child + "/home", parent).status())
        .isEqualTo(200);
    assertThat(api.get("/api/v1/portal/children/" + child + "/timetable", parent).status())
        .isEqualTo(200);
    assertThat(api.get("/api/v1/portal/children/" + child + "/attendance", parent).status())
        .isEqualTo(200);
    assertThat(api.get("/api/v1/portal/children/" + child + "/invoices", parent).status())
        .isEqualTo(200);
    assertThat(api.get("/api/v1/portal/notices", parent).status()).isEqualTo(200);
    assertThat((String) api.get("/api/v1/portal/me", parent).json("$.guardianName"))
        .isEqualTo("보호자");

    assertThat(api.get("/api/v1/portal/children/" + other + "/home", parent).status())
        .isEqualTo(404);
    assertThat(api.get("/api/v1/portal/children/" + other + "/invoices", parent).status())
        .isEqualTo(404);
    // 보호자는 학원 백오피스 API를 쓸 수 없다
    assertThat(api.get(STUDENTS, parent).status()).isEqualTo(403);

    // 학원 화면에는 '포털 가입'으로 보인다
    assertThat(
            (Boolean)
                api.get(STUDENTS + "/" + child + "/detail", owner)
                    .json("$.student.guardians[0].portalLinked"))
        .isTrue();
  }

  @Test
  @DisplayName("학원 직원은 학생을 지정해 그 보호자의 포털 화면을 미리 본다 (지정 안 하면 400)")
  void staffPreview() {
    UUID cg = testData().classGroup(demo, "미리보기반-" + suffix(), 200_000);
    String child =
        createStudent("미리보기자녀" + suffix(), "010-0000-" + (1000 + (int) (Math.random() * 8999)), cg);

    assertThat(api.get("/api/v1/portal/children", owner).status()).isEqualTo(400);
    Response children = api.get("/api/v1/portal/children?studentId=" + child, owner);
    assertThat(children.status()).as(children.body()).isEqualTo(200);
    assertThat((List<String>) children.json("$[*].id")).containsExactly(child);
    assertThat(
            (String) api.get("/api/v1/portal/me?studentId=" + child, owner).json("$.guardianName"))
        .isEqualTo("보호자");
    for (String path : List.of("home", "timetable", "attendance", "invoices")) {
      assertThat(api.get("/api/v1/portal/children/" + child + "/" + path, owner).status())
          .as(path)
          .isEqualTo(200);
    }
    assertThat(api.get("/api/v1/portal/notices?studentId=" + child, owner).status()).isEqualTo(200);
    assertThat(api.get("/api/v1/portal/children/" + UUID.randomUUID() + "/home", owner).status())
        .isEqualTo(404);
  }

  @Test
  @DisplayName("로그인 화면의 '학부모 가입': 초대 코드(소문자·하이픈 없이 입력해도 됨)로 가입한다")
  void joinWithInviteCode() {
    String phone =
        "010-8"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    String child = createStudent("코드가입" + suffix(), phone, null);
    String guardianId =
        api.get(STUDENTS + "/" + child + "/detail", owner).json("$.student.guardians[0].id");
    Response invite =
        api.post(
            STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite",
            owner,
            Map.of());
    String code = invite.json("$.code");
    assertThat(code).matches("^[2-9A-Z]{4}-[2-9A-Z]{4}$");

    String typed = code.replace("-", "").toLowerCase();
    Response view = api.get("/api/v1/public/portal-invitations/" + typed, null);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((List<String>) view.json("$.children")).hasSize(1);

    String loginId = "code" + suffix().substring(0, 6);
    Response accepted =
        api.post(
            "/api/v1/public/portal-invitations/" + typed + "/accept",
            null,
            Map.of(
                "phoneLast4",
                phone.substring(phone.length() - 4),
                "loginId",
                loginId,
                "password",
                "parent-pass-1234"));
    assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
    String parent = api.loginToTenant(loginId, "parent-pass-1234");
    assertThat((List<String>) api.get("/api/v1/portal/children", parent).json("$[*].id"))
        .containsExactly(child);
    // 쓴 코드는 다시 쓸 수 없고, 없는 코드는 404
    assertThat(api.get("/api/v1/public/portal-invitations/" + code, null).status()).isEqualTo(409);
    assertThat(api.get("/api/v1/public/portal-invitations/ZZZZ-ZZZZ", null).status())
        .isEqualTo(404);
  }

  @Test
  @DisplayName("잘못된·만료된 초대 링크")
  void invalidToken() {
    assertThat(api.get("/api/v1/public/portal-invitations/" + "x".repeat(43), null).status())
        .isEqualTo(404);
    assertThat(api.get("/api/v1/public/portal-invitations/short", null).status()).isEqualTo(404);
  }

  @Test
  @DisplayName("학생 상세에서 보호자 포털 아이디 확인·비밀번호 변경. 학원 직원 계정과 같은 계정은 바꿀 수 없다")
  void guardianPortalAccount() {
    String phone =
        "010-8"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    String child = createStudent("계정자녀" + suffix(), phone, null);
    String guardianId =
        api.get(STUDENTS + "/" + child + "/detail", owner).json("$.student.guardians[0].id");
    String account = STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-account";
    assertThat((Boolean) api.get(account, owner).json("$.linked")).isFalse();
    assertThat(api.post(account + "/password", owner, Map.of()).status()).isEqualTo(409);

    String token = joinToken(child, guardianId);
    String loginId = "acct" + suffix().substring(0, 6);
    api.post(
        "/api/v1/public/portal-invitations/" + token + "/accept",
        null,
        Map.of(
            "phoneLast4",
            phone.substring(phone.length() - 4),
            "loginId",
            loginId,
            "password",
            "parent-pass-1234"));

    Response view = api.get(account, owner);
    assertThat((String) view.json("$.loginId")).isEqualTo(loginId);
    assertThat((Boolean) view.json("$.resettable")).isTrue();

    // 직접 입력: 규칙 위반 400, 맞으면 새 비밀번호로만 로그인
    assertThat(api.post(account + "/password", owner, Map.of("newPassword", "short")).status())
        .isEqualTo(400);
    Response typed = api.post(account + "/password", owner, Map.of("newPassword", "new-pass-5678"));
    assertThat(typed.status()).as(typed.body()).isEqualTo(200);
    assertThat((String) typed.json("$.temporaryPassword")).isNull();
    assertThat(
            api.post(
                    "/api/v1/auth/login",
                    null,
                    Map.of("loginId", loginId, "password", "parent-pass-1234"))
                .status())
        .isEqualTo(401);
    api.loginToTenant(loginId, "new-pass-5678");

    // 자동 생성: 임시 비밀번호를 한 번 돌려준다
    Response generated = api.post(account + "/password", owner, Map.of());
    String temp = generated.json("$.temporaryPassword");
    assertThat(temp).hasSize(10);
    api.loginToTenant(loginId, temp);

    // 원장 계정으로 보호자 가입(기존 계정 연결)하면 직원 계정이므로 변경 불가
    String phone2 = "010-8" + phone.substring(5, 8) + "-" + phone.substring(9, 12) + "1";
    String child2 = createStudent("원장자녀" + suffix(), phone2, null);
    String guardian2 =
        api.get(STUDENTS + "/" + child2 + "/detail", owner).json("$.student.guardians[0].id");
    api.post(
        "/api/v1/public/portal-invitations/" + joinToken(child2, guardian2) + "/accept",
        null,
        Map.of(
            "phoneLast4", phone2.substring(phone2.length() - 4),
            "loginId", "owner",
            "password", "owner123!"));
    String account2 = STUDENTS + "/" + child2 + "/guardians/" + guardian2 + "/portal-account";
    assertThat((Boolean) api.get(account2, owner).json("$.linked")).isTrue();
    assertThat((Boolean) api.get(account2, owner).json("$.resettable")).isFalse();
    assertThat(api.post(account2 + "/password", owner, Map.of()).status()).isEqualTo(409);
  }

  private String joinToken(String child, String guardianId) {
    String link =
        api.post(
                STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite",
                owner,
                Map.of())
            .json("$.link");
    return link.substring(link.indexOf("token=") + 6);
  }

  private String createStudent(String name, String guardianPhone, UUID classGroupId) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone),
                "tuitions",
                classGroupId == null
                    ? List.of()
                    : List.of(Map.of("classGroupId", classGroupId.toString()))));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
