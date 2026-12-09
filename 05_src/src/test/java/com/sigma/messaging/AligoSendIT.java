package com.sigma.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * 알리고 연동: 운영 콘솔에서 대행사를 알리고로 저장하고, 알림톡(템플릿 조회 → 본문·버튼을 템플릿대로 맞춰 발송)과 문자를 보낸다. 알리고 공식 문서의 요청 형식(form,
 * apikey·userid·senderkey·tpl_code·receiver_1·message_1·button_1)을 그대로 검증한다.
 */
class AligoSendIT extends IntegrationTestSupport {

  static final FakeVendorServer ALIGO = new FakeVendorServer();
  private static final String MESSAGING = "/api/v1/platform/integrations/messaging";
  private static final String TEMPLATE = "[#{학원명}] #{학생명} 학생이 오늘 수업에 출석하지 않았습니다.";

  @DynamicPropertySource
  static void vendor(DynamicPropertyRegistry registry) {
    registry.add("sigma.messaging.aligo-kakao-base-url", ALIGO::baseUrl);
    registry.add("sigma.messaging.aligo-sms-base-url", ALIGO::baseUrl);
  }

  @AfterAll
  static void stop() {
    ALIGO.close();
  }

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String admin;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    ALIGO.clear();
    ALIGO.respond(
        200,
        r ->
            switch (r.path()) {
              case "/akv10/template/list/" ->
                  "{\"code\":0,\"message\":\"정상적으로 처리되었습니다.\",\"list\":[{\"templtCode\":\"TP_0001\",\"templtName\":\"결석 안내\",\"templtContent\":\""
                      + TEMPLATE
                      + "\",\"buttons\":[{\"ordering\":\"1\",\"name\":\"학원 홈페이지\",\"linkType\":\"WL\",\"linkTypeName\":\"웹링크\",\"linkMo\":\"https://sigma.example\",\"linkPc\":\"\"}]}]}";
              case "/akv10/alimtalk/send/" ->
                  "{\"code\":0,\"message\":\"성공적으로 전송요청 하였습니다.\",\"info\":{\"type\":\"AT\",\"mid\":422222222,\"current\":\"100\",\"unit\":6.5,\"total\":6.5,\"scnt\":1,\"fcnt\":0}}";
              case "/send/" ->
                  "{\"result_code\":\"1\",\"message\":\"success\",\"msg_id\":\"123456789\",\"success_cnt\":1,\"error_cnt\":0,\"msg_type\":\"SMS\"}";
              default -> "{\"code\":-99,\"message\":\"unknown\"}";
            });
    Map<String, Object> body = new HashMap<>();
    body.put("vendor", "ALIGO");
    body.put("apiKey", "sigmauser");
    body.put("apiSecret", "aligo-api-key-5678");
    body.put("smsSenderNumber", "1588-0000");
    body.put("sharedChannelId", "@시그마알림");
    body.put("sharedSenderKey", "b".repeat(36) + "9999");
    body.put("smsFallback", true);
    var saved = api.put(MESSAGING, admin, body);
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
  }

  @AfterEach
  void restore() {
    platformDb
        .jdbc()
        .sql("update messaging_setting set vendor = 'NHN_CLOUD' where id = 1")
        .update();
  }

  private static Map<String, String> form(String body) {
    Map<String, String> out = new HashMap<>();
    for (String pair : body.split("&")) {
      int eq = pair.indexOf('=');
      out.put(
          URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
          URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
    }
    return out;
  }

  @Test
  @DisplayName("알리고로 저장하면 비밀 값은 끝 4자리만 보이고, 알림톡은 템플릿 본문·버튼을 맞춰 보낸다")
  void alimtalkUsesTemplate() {
    var view = api.get(MESSAGING, admin);
    assertThat((String) view.json("$.vendor")).isEqualTo("ALIGO");
    assertThat(view.body()).doesNotContain("aligo-api-key-5678");
    assertThat((String) view.json("$.apiSecret.last4")).isEqualTo("5678");

    var test =
        api.post(
            MESSAGING + "/test",
            admin,
            Map.of(
                "phone",
                "010-1234-5678",
                "templateCode",
                "TP_0001",
                "variables",
                Map.of("학원명", "시그마", "학생명", "김민준")));
    assertThat(test.status()).as(test.body()).isEqualTo(200);
    assertThat((Boolean) test.json("$.ok")).as(test.body()).isTrue();
    assertThat((String) test.json("$.requestId")).isEqualTo("422222222");

    List<FakeVendorServer.Received> calls = ALIGO.received();
    assertThat(calls)
        .extracting(FakeVendorServer.Received::path)
        .containsExactly("/akv10/template/list/", "/akv10/alimtalk/send/");
    Map<String, String> send = form(calls.get(1).body());
    assertThat(send)
        .containsEntry("apikey", "aligo-api-key-5678")
        .containsEntry("userid", "sigmauser")
        .containsEntry("senderkey", "b".repeat(36) + "9999")
        .containsEntry("tpl_code", "TP_0001")
        .containsEntry("sender", "15880000")
        .containsEntry("receiver_1", "01012345678")
        .containsEntry("subject_1", "결석 안내")
        .containsEntry("message_1", "[시그마] 김민준 학생이 오늘 수업에 출석하지 않았습니다.")
        .containsEntry("failover", "Y");
    assertThat(send.get("button_1")).contains("\"linkType\":\"WL\"").contains("학원 홈페이지");
  }

  @Test
  @DisplayName("알리고에 없는 템플릿이면 보내지 않고 사유를 알려 준다, 문자는 같은 아이디·키로 보낸다")
  void missingTemplateAndSms() {
    var missing =
        api.post(
            MESSAGING + "/test",
            admin,
            Map.of("phone", "010-1234-5678", "templateCode", "NOPE", "variables", Map.of()));
    assertThat((Boolean) missing.json("$.ok")).isFalse();
    assertThat((String) missing.json("$.message")).contains("NOPE");
    assertThat(ALIGO.received())
        .extracting(FakeVendorServer.Received::path)
        .doesNotContain("/akv10/alimtalk/send/");

    ALIGO.clear();
    var sms =
        api.post(MESSAGING + "/test-sms", admin, Map.of("phone", "010-1234-5678", "text", "테스트"));
    assertThat((Boolean) sms.json("$.ok")).as(sms.body()).isTrue();
    Map<String, String> sent = form(ALIGO.received().getLast().body());
    assertThat(sent)
        .containsEntry("key", "aligo-api-key-5678")
        .containsEntry("user_id", "sigmauser")
        .containsEntry("sender", "15880000")
        .containsEntry("receiver", "01012345678")
        .containsEntry("msg", "테스트")
        .containsEntry("msg_type", "SMS");
  }
}
