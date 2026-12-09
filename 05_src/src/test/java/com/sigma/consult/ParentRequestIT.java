package com.sigma.consult;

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

/** 학부모 요청사항: 포털 작성 → 직원 목록·알림 → 강사 답변 → 포털 답변·알림 → 추가 글 → 완료, 접근 제한. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ParentRequestIT extends IntegrationTestSupport {

  private static final String STUDENTS = "/api/v1/academy/students";
  private static final String STAFF = "/api/v1/academy/parent-requests";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("요청 작성 → 직원 알림 → 강사 답변 → 포털 알림·읽음 → 추가 글로 다시 대기 → 완료")
  void requestReplyFlow() {
    String phone = randomPhone();
    String child = createStudent("요청자녀" + suffix().substring(0, 4), phone);
    String parent = joinPortal(child, phone);
    String portal = "/api/v1/portal/children/" + child + "/requests";

    Response created =
        api.post(
            portal,
            parent,
            Map.of("category", "CONSULT", "content", "수학 진도 상담을 받고 싶습니다.\n평일 저녁이 좋아요."));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    assertThat((String) created.json("$.status")).isEqualTo("REQUESTED");

    // 직원: 답변 대기 목록·요약·상단 알림
    assertThat((List<String>) api.get(STAFF + "?status=REQUESTED", owner).json("$[*].id"))
        .contains(id);
    assertThat((Integer) api.get(STAFF + "/summary", owner).json("$.requested")).isPositive();
    List<String> links = api.get("/api/v1/academy/notifications", owner).json("$.items[*].link");
    assertThat(links).contains("/requests?id=" + id);

    // 강사(상담 권한 있음)가 답변 → 답변함
    String teacher = api.loginToTenant("teacher1", "teacher123!");
    Response replied =
        api.post(STAFF + "/" + id + "/replies", teacher, Map.of("content", "목요일 7시에 뵙겠습니다."));
    assertThat(replied.status()).as(replied.body()).isEqualTo(200);
    assertThat((String) replied.json("$.status")).isEqualTo("ANSWERED");
    assertThat((String) replied.json("$.replies[0].authorName")).endsWith("선생님");
    assertThat((List<String>) api.get(STAFF + "?status=REQUESTED", owner).json("$[*].id"))
        .doesNotContain(id);

    // 포털: 답변(상담 이력)과 알림
    Response mine = api.get(portal, parent);
    assertThat(mine.status()).isEqualTo(200);
    assertThat((List<String>) mine.json("$[?(@.id == '" + id + "')].replies[0].authorType"))
        .containsExactly("STAFF");
    Response inbox = api.get("/api/v1/portal/notifications", parent);
    assertThat(inbox.status()).as(inbox.body()).isEqualTo(200);
    List<String> replyKeys = inbox.json("$.items[?(@.type == 'REQUEST_REPLY')].key");
    assertThat(replyKeys).hasSize(1);
    assertThat((List<String>) inbox.json("$.items[?(@.type == 'REQUEST_REPLY')].link"))
        .containsExactly("/portal/notices?request=" + id + "&child=" + child);
    assertThat((List<Boolean>) inbox.json("$.items[?(@.type == 'REQUEST_REPLY')].read"))
        .containsExactly(false);
    int unread = inbox.json("$.unread");

    Response read =
        api.post("/api/v1/portal/notifications/read", parent, Map.of("keys", replyKeys));
    assertThat(read.status()).as(read.body()).isEqualTo(200);
    assertThat((Integer) read.json("$.unread")).isEqualTo(unread - 1);
    assertThat((List<Boolean>) read.json("$.items[?(@.type == 'REQUEST_REPLY')].read"))
        .containsExactly(true);

    // 학부모 추가 글 → 다시 답변 대기
    Response follow =
        api.post(portal + "/" + id + "/replies", parent, Map.of("content", "8시도 가능할까요?"));
    assertThat(follow.status()).as(follow.body()).isEqualTo(200);
    assertThat((String) follow.json("$.status")).isEqualTo("REQUESTED");
    assertThat((List<String>) follow.json("$.replies[*].authorName"))
        .containsExactly(replied.<String>json("$.replies[0].authorName"), "나");

    // 완료 처리, 학생 상세에서도 보인다
    Response done = api.put(STAFF + "/" + id + "/status", owner, Map.of("status", "DONE"));
    assertThat(done.status()).as(done.body()).isEqualTo(200);
    assertThat((String) done.json("$.status")).isEqualTo("DONE");
    Response byStudent = api.get(STUDENTS + "/" + child + "/parent-requests", owner);
    assertThat((List<String>) byStudent.json("$[*].id")).containsExactly(id);
    assertThat((List<Object>) byStudent.json("$[0].replies")).hasSize(2);

    // 취소는 답변 대기일 때만
    Response second =
        api.post(portal, parent, Map.of("category", "ABSENCE", "content", "내일 결석합니다."));
    String secondId = second.json("$.id");
    Response canceled = api.post(portal + "/" + secondId + "/cancel", parent, Map.of());
    assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
    assertThat((String) canceled.json("$.status")).isEqualTo("CANCELED");
    assertThat(api.post(portal + "/" + secondId + "/cancel", parent, Map.of()).status())
        .isEqualTo(409);
  }

  @Test
  @DisplayName("다른 집 자녀는 404, 직원 미리보기는 읽기만, 잘못된 입력은 400")
  void accessRules() {
    String phoneA = randomPhone();
    String childA = createStudent("가족A" + suffix().substring(0, 4), phoneA);
    String parentA = joinPortal(childA, phoneA);
    String phoneB = randomPhone();
    String childB = createStudent("가족B" + suffix().substring(0, 4), phoneB);
    String parentB = joinPortal(childB, phoneB);
    String portalA = "/api/v1/portal/children/" + childA + "/requests";

    Response created = api.post(portalA, parentA, Map.of("content", "문의드립니다."));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat((String) created.json("$.category")).isEqualTo("CONSULT");
    String id = created.json("$.id");

    assertThat(api.get(portalA, parentB).status()).isEqualTo(404);
    assertThat(api.post(portalA, parentB, Map.of("content", "x")).status()).isEqualTo(404);
    assertThat(api.post(portalA + "/" + id + "/replies", parentB, Map.of("content", "x")).status())
        .isEqualTo(404);
    // B의 알림에는 A의 것이 없다
    assertThat(api.get("/api/v1/portal/notifications", parentB).body()).doesNotContain(childA);

    // 직원 미리보기: 읽기 가능, 쓰기 403, 알림은 학생 지정
    assertThat(api.get(portalA, owner).status()).isEqualTo(200);
    assertThat(api.post(portalA, owner, Map.of("content", "x")).status()).isEqualTo(403);
    assertThat(api.get("/api/v1/portal/notifications?studentId=" + childA, owner).status())
        .isEqualTo(200);
    assertThat(api.get("/api/v1/portal/notifications", owner).status()).isEqualTo(400);

    // 입력 검증
    assertThat(api.post(portalA, parentA, Map.of("content", " ")).status()).isEqualTo(400);
    assertThat(api.post(portalA, parentA, Map.of("category", "NOPE", "content", "x")).status())
        .isEqualTo(400);
    assertThat(api.post(portalA, parentA, Map.of("content", "가".repeat(2001))).status())
        .isEqualTo(400);
    assertThat(api.put(STAFF + "/" + id + "/status", owner, Map.of("status", "CANCELED")).status())
        .isEqualTo(400);
    assertThat(api.get(STAFF + "/" + UUID.randomUUID(), owner).status()).isEqualTo(404);
  }

  private String createStudent(String name, String guardianPhone) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중1",
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  /** 보호자 초대 → 가입 → 로그인 토큰 */
  private String joinPortal(String studentId, String phone) {
    String guardianId =
        api.get(STUDENTS + "/" + studentId + "/detail", owner).json("$.student.guardians[0].id");
    Response invite =
        api.post(
            STUDENTS + "/" + studentId + "/guardians/" + guardianId + "/portal-invite",
            owner,
            Map.of());
    assertThat(invite.status()).as(invite.body()).isEqualTo(200);
    String token = invite.json("$.token");
    String loginId = "pr" + suffix().substring(0, 6);
    Response accepted =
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
    assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
    return api.loginToTenant(loginId, "parent-pass-1234");
  }

  private static String randomPhone() {
    return "010-5"
        + String.format("%03d", (int) (Math.random() * 1000))
        + "-"
        + String.format("%04d", (int) (Math.random() * 10000));
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
