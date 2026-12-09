package com.sigma.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 메인 홈페이지 공개 API(요금제·메일 문의·문의게시판·실시간 채팅)와 운영 콘솔 고객 문의. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class SiteInquiryIT extends IntegrationTestSupport {

  private static final String PUB = "/api/v1/public/site";
  private static final String ADMIN = "/api/v1/platform/inquiries";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String admin;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
  }

  /** 테스트마다 다른 IP로 보내 요청 제한이 서로 섞이지 않게 한다 */
  private static String ip() {
    return "10."
        + (int) (Math.random() * 250)
        + "."
        + (int) (Math.random() * 250)
        + "."
        + (1 + (int) (Math.random() * 250));
  }

  private Response pub(
      String method, String path, Object body, String ip, Map<String, String> headers) {
    return api.send(method, PUB + path, null, body, headers, ip);
  }

  @Test
  @DisplayName("공개 요금제: 공개·사용 중인 요금제와 기능·AI 한도")
  void plans() {
    Response plans = api.get(PUB + "/plans", null);
    assertThat(plans.status()).as(plans.body()).isEqualTo(200);
    assertThat((List<String>) plans.json("$[*].code")).contains("BASIC", "STANDARD", "PREMIUM");
    assertThat((List<Object>) plans.json("$[?(@.code == 'STANDARD')].features[*].code"))
        .contains("STUDENT_LIMIT");
    assertThat((List<Object>) plans.json("$[?(@.code == 'STANDARD')].ai.overagePolicy"))
        .containsExactly("CHARGE");
    assertThat(api.get(PUB + "/info", null).status()).isEqualTo(200);
  }

  @Test
  @DisplayName("메일 문의: 숨김 필드는 저장 안 함, 동의 필수, IP당 10분 5건, 운영 콘솔에서 처리 완료")
  void inquiries() {
    String ip = ip();
    String email = "q" + UUID.randomUUID().toString().substring(0, 6) + "@test.example";
    Map<String, Object> ok =
        new HashMap<>(
            Map.of(
                "name", "문의자",
                "email", email,
                "category", "SUBSCRIPTION",
                "message", "학생 120명 학원인데 도입 비용이 궁금합니다.",
                "agreePrivacy", true));
    Map<String, Object> noAgree = new HashMap<>(ok);
    noAgree.put("agreePrivacy", false);
    assertThat(pub("POST", "/inquiries", noAgree, ip, Map.of()).status()).isEqualTo(400);

    Map<String, Object> bot = new HashMap<>(ok);
    bot.put("website", "http://spam.example");
    Response spam = pub("POST", "/inquiries", bot, ip, Map.of());
    assertThat(spam.status()).isEqualTo(201);
    assertThat((Object) spam.json("$.id")).isNull();

    Response created = pub("POST", "/inquiries", ok, ip, Map.of());
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");

    List<String> emails = api.get(ADMIN + "/inquiries?status=NEW", admin).json("$[*].email");
    assertThat(emails).contains(email).doesNotHaveDuplicates();

    Response done =
        api.put(ADMIN + "/inquiries/" + id, admin, Map.of("status", "DONE", "memo", "견적 안내함"));
    assertThat(done.status()).as(done.body()).isEqualTo(200);
    assertThat((String) done.json("$.handledBy")).isNotBlank();
    assertThat((String) done.json("$.memo")).isEqualTo("견적 안내함");

    // 같은 IP: 숨김 1 + 정상 1 = 2건 → 3건 더 되고 그다음은 429
    for (int i = 0; i < 3; i++) {
      assertThat(pub("POST", "/inquiries", ok, ip, Map.of()).status()).isEqualTo(201);
    }
    Response limited = pub("POST", "/inquiries", ok, ip, Map.of());
    assertThat(limited.status()).isEqualTo(429);
    assertThat(pub("POST", "/inquiries", ok, ip(), Map.of()).status()).isEqualTo(201);
  }

  @Test
  @DisplayName("문의게시판: 이름 가림, 비밀글은 비밀번호로만, 비밀번호로 삭제, 운영자 답변·숨김")
  void board() {
    String ip = ip();
    String tag = UUID.randomUUID().toString().substring(0, 6);
    Response open =
        pub(
            "POST",
            "/board",
            Map.of(
                "title", "출결 문자 문의 " + tag,
                "category", "USAGE",
                "content", "등원 알림 문자가 보호자에게 가지 않아요.",
                "authorName", "김지훈",
                "password", "1234",
                "isPrivate", false),
            ip,
            Map.of());
    assertThat(open.status()).as(open.body()).isEqualTo(201);
    String openId = open.json("$.id");
    Response secret =
        pub(
            "POST",
            "/board",
            Map.of(
                "title", "결제 문의 " + tag,
                "category", "BILLING",
                "content", "세금계산서 발행이 가능한가요? 사업자번호는 비공개로.",
                "authorName", "박정민",
                "email", "pay-" + tag + "@test.example",
                "password", "secret9",
                "isPrivate", true),
            ip,
            Map.of());
    String secretId = secret.json("$.id");

    Response list = api.get(PUB + "/board?q=" + tag, null);
    assertThat(list.status()).isEqualTo(200);
    assertThat((Integer) list.json("$.total")).isEqualTo(2);
    assertThat((List<String>) list.json("$.items[*].authorName"))
        .containsExactlyInAnyOrder("김*훈", "박*민");
    assertThat(list.body()).doesNotContain("pay-" + tag);

    Response locked = api.get(PUB + "/board/" + secretId, null);
    assertThat(locked.status()).isEqualTo(403);
    assertThat((String) locked.json("$.code")).isEqualTo("BOARD_LOCKED");
    assertThat(
            pub("GET", "/board/" + secretId, null, ip, Map.of("X-Board-Password", "nope")).status())
        .isEqualTo(403);
    Response unlocked =
        pub("GET", "/board/" + secretId, null, ip, Map.of("X-Board-Password", "secret9"));
    assertThat(unlocked.status()).isEqualTo(200);
    assertThat((String) unlocked.json("$.content")).contains("세금계산서");
    assertThat((Integer) api.get(PUB + "/board/" + openId, null).json("$.views")).isEqualTo(1);

    // 운영자: 비밀글도 전체 보기, 답변, 숨김
    List<String> unanswered = api.get(ADMIN + "/board?status=UNANSWERED", admin).json("$[*].id");
    assertThat(unanswered).contains(openId, secretId);
    Response detail = api.get(ADMIN + "/board/" + secretId, admin);
    assertThat((String) detail.json("$.authorName")).isEqualTo("박정민");
    Response answered =
        api.put(ADMIN + "/board/" + secretId + "/answer", admin, Map.of("content", "네, 발행됩니다."));
    assertThat(answered.status()).as(answered.body()).isEqualTo(200);
    assertThat((Boolean) answered.json("$.answered")).isTrue();
    Response withAnswer =
        pub("GET", "/board/" + secretId, null, ip, Map.of("X-Board-Password", "secret9"));
    assertThat((String) withAnswer.json("$.answer.content")).isEqualTo("네, 발행됩니다.");

    assertThat(
            api.put(ADMIN + "/board/" + secretId + "/hidden", admin, Map.of("hidden", true))
                .status())
        .isEqualTo(200);
    assertThat(
            pub("GET", "/board/" + secretId, null, ip, Map.of("X-Board-Password", "secret9"))
                .status())
        .isEqualTo(404);
    assertThat((Integer) api.get(PUB + "/board?q=" + tag, null).json("$.total")).isEqualTo(1);

    // 작성자 삭제: 비밀번호가 맞아야
    assertThat(
            pub("DELETE", "/board/" + openId, null, ip, Map.of("X-Board-Password", "0000"))
                .status())
        .isEqualTo(403);
    assertThat(
            pub("DELETE", "/board/" + openId, null, ip, Map.of("X-Board-Password", "1234"))
                .status())
        .isEqualTo(204);
    assertThat(api.get(PUB + "/board/" + openId, null).status()).isEqualTo(404);
    assertThat(api.delete(ADMIN + "/board/" + secretId, admin).status()).isEqualTo(204);
  }

  @Test
  @DisplayName("실시간 채팅: 방문자 메시지 → 운영자 안 읽음 → 답변 → 방문자가 이어 받기 → 종료 후 전송 불가")
  void chat() {
    String ip = ip();
    Response started =
        pub("POST", "/chats", Map.of("name", "상담희망", "email", "chat@test.example"), ip, Map.of());
    assertThat(started.status()).as(started.body()).isEqualTo(201);
    String sessionId = started.json("$.sessionId");
    String token = started.json("$.visitorToken");
    Map<String, String> auth = Map.of("X-Chat-Token", token);

    assertThat(
            pub(
                    "POST",
                    "/chats/" + sessionId + "/messages",
                    Map.of("content", "안녕하세요"),
                    ip,
                    Map.of())
                .status())
        .isEqualTo(404);
    Response sent =
        pub(
            "POST",
            "/chats/" + sessionId + "/messages",
            Map.of("content", "체험 기간이 며칠인가요?"),
            ip,
            auth);
    assertThat(sent.status()).as(sent.body()).isEqualTo(200);
    String visitorMsg = sent.json("$.id");

    Response summary = api.get(ADMIN + "/summary", admin);
    assertThat((Integer) summary.json("$.unreadChats")).isGreaterThanOrEqualTo(1);
    List<Integer> unread =
        api.get(ADMIN + "/chats", admin).json("$[?(@.id == '" + sessionId + "')].unread");
    assertThat(unread).containsExactly(1);
    assertThat((Boolean) api.get(PUB + "/info", null).json("$.operatorOnline")).isTrue();

    Response thread = api.get(ADMIN + "/chats/" + sessionId + "/messages", admin);
    assertThat((List<String>) thread.json("$.messages[*].content")).contains("체험 기간이 며칠인가요?");
    assertThat(
            api.get(ADMIN + "/chats", admin)
                .json("$[?(@.id == '" + sessionId + "')].unread")
                .toString())
        .isEqualTo("[0]");

    Response reply =
        api.post(ADMIN + "/chats/" + sessionId + "/messages", admin, Map.of("content", "14일입니다."));
    assertThat(reply.status()).as(reply.body()).isEqualTo(200);

    Response next =
        pub("GET", "/chats/" + sessionId + "/messages?afterId=" + visitorMsg, null, ip, auth);
    assertThat(next.status()).isEqualTo(200);
    assertThat((List<String>) next.json("$.messages[?(@.sender == 'OPERATOR')].content"))
        .containsExactly("14일입니다.");
    assertThat((List<String>) next.json("$.messages[*].id")).doesNotContain(visitorMsg);

    assertThat(pub("POST", "/chats/" + sessionId + "/close", null, ip, auth).status())
        .isEqualTo(204);
    assertThat(
            pub("POST", "/chats/" + sessionId + "/messages", Map.of("content", "하나 더"), ip, auth)
                .status())
        .isEqualTo(409);
    assertThat(
            (String)
                pub("GET", "/chats/" + sessionId + "/messages", null, ip, auth).json("$.status"))
        .isEqualTo("CLOSED");
  }

  @Test
  @DisplayName("운영 콘솔 고객 문의는 운영자만, 설정 저장")
  void adminOnlyAndSettings() {
    String owner = api.loginToTenant("owner", "owner123!");
    assertThat(api.get(ADMIN + "/summary", owner).status()).isEqualTo(403);
    assertThat(api.get(ADMIN + "/summary", null).status()).isEqualTo(401);

    Response saved =
        api.put(
            ADMIN + "/settings",
            admin,
            Map.of(
                "notifyEmail", "cs@test.example",
                "chatNotice", "평일 9시~6시 상담",
                "chatHoursText", "지금은 상담 시간이 아닙니다."));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((String) api.get(ADMIN + "/settings", admin).json("$.notifyEmail"))
        .isEqualTo("cs@test.example");
    assertThat((String) api.get(PUB + "/info", null).json("$.chatNotice")).isEqualTo("평일 9시~6시 상담");
    assertThat(
            api.put(
                    ADMIN + "/settings",
                    admin,
                    Map.of("notifyEmail", "not-an-email", "chatNotice", "a", "chatHoursText", "b"))
                .status())
        .isEqualTo(400);
  }
}
