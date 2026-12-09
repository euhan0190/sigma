package com.sigma.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.FakeVendorServer;
import com.sigma.support.IntegrationTestSupport;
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

/** 운영 콘솔 > 메시지 포인트: 1건당 차감 포인트(기본·학원별), 공용 알림톡 허용, 학원별 잔액·내역. */
class MessagePointIT extends IntegrationTestSupport {

  static final FakeVendorServer NHN = new FakeVendorServer();
  private static final String PRICES = "/api/v1/platform/message-points/prices";

  @DynamicPropertySource
  static void vendor(DynamicPropertyRegistry registry) {
    registry.add("sigma.messaging.nhn-base-url", NHN::baseUrl);
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @AfterAll
  static void stop() {
    NHN.close();
  }

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  private ApiClient api;
  private String admin;
  private String owner;
  private String tenantId;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    owner = api.loginToTenant("owner", "owner123!");
    tenantId = api.get("/api/v1/auth/me", owner).json("$.tenant.id");
    NHN.clear();
    NHN.respond(
        200, r -> result(JsonPath.<List<Object>>read(r.body(), "$.recipientList").size(), 0));
    var saved =
        api.put(
            "/api/v1/platform/integrations/messaging",
            admin,
            Map.of(
                "vendor", "NHN_CLOUD",
                "apiKey", "APPKEY123",
                "apiSecret", "SECRET-xyz-9876",
                "smsSenderNumber", "1588-0000",
                "sharedChannelId", "@시그마알림",
                "sharedSenderKey", "a".repeat(36) + "7777"));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    api.post(
        "/api/v1/platform/tenants/" + tenantId + "/message-points",
        admin,
        Map.of("amount", 1000, "memo", "테스트 충전"));
  }

  @AfterEach
  void restore() {
    api.put(PRICES, admin, Map.of("alimtalk", 1, "sms", 1, "lms", 1));
    policy(true, null);
  }

  private static String result(int count, int code) {
    StringBuilder results = new StringBuilder();
    for (int i = 0; i < count; i++) {
      results
          .append(i == 0 ? "" : ",")
          .append("{\"recipientSeq\":")
          .append(i + 1)
          .append(",\"resultCode\":")
          .append(code)
          .append(",\"resultMessage\":\"")
          .append(code == 0 ? "SUCCESS" : "FAIL")
          .append("\"}");
    }
    return "{\"header\":{\"resultCode\":0,\"resultMessage\":\"SUCCESS\",\"isSuccessful\":true},\"message\":{\"requestId\":\"REQ-P\",\"sendResults\":["
        + results
        + "]}}";
  }

  private void policy(boolean useShared, Integer alimtalk) {
    Map<String, Object> prices = new HashMap<>();
    prices.put("alimtalk", alimtalk);
    prices.put("sms", null);
    prices.put("lms", null);
    var r =
        api.put(
            "/api/v1/platform/tenants/" + tenantId + "/message-policy",
            admin,
            Map.of("useSharedChannel", useShared, "prices", prices));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
  }

  private String template() {
    var t =
        api.post(
            "/api/v1/academy/message-templates",
            owner,
            Map.of(
                "name", "포인트 안내",
                "content", "[#{학원명}] 안내드립니다.",
                "alimtalkTemplateCode", "POINT_01"));
    assertThat(t.status()).as(t.body()).isEqualTo(201);
    return t.json("$.id");
  }

  private Map<String, Object> sendTo(String templateId, List<String> phones) {
    return Map.of(
        "templateId", templateId, "recipients", Map.of("scope", "PHONES", "phones", phones));
  }

  private long balance() {
    return ((Number) api.get("/api/v1/academy/message-points", owner).json("$.balance"))
        .longValue();
  }

  @Test
  @DisplayName("기본 단가와 학원별 단가만큼 차감하고, 실패한 건은 발송 당시 단가로 돌려준다")
  void unitPrices() {
    var saved = api.put(PRICES, admin, Map.of("alimtalk", 3, "sms", 2, "lms", 5));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((Integer) api.get(PRICES, admin).json("$.prices.lms")).isEqualTo(5);
    assertThat((Integer) api.get("/api/v1/academy/message-points", owner).json("$.prices.ALIMTALK"))
        .isEqualTo(3);

    String templateId = template();
    List<String> phones = List.of("010-7000-0001", "010-7000-0002");
    var estimate =
        api.post("/api/v1/academy/message-sends/estimate", owner, sendTo(templateId, phones));
    assertThat(((Number) estimate.json("$.points")).longValue()).isEqualTo(6);

    long before = balance();
    var send = api.post("/api/v1/academy/message-sends", owner, sendTo(templateId, phones));
    assertThat(send.status()).as(send.body()).isEqualTo(202);
    assertThat(((Number) send.json("$.pointsReserved")).longValue()).isEqualTo(6);
    assertThat(balance()).isEqualTo(before - 6);
    dispatcher.dispatchDue();
    assertThat(balance()).isEqualTo(before - 6);

    // 학원별 단가 5P, 대행사가 거절하면 5P를 돌려준다
    policy(true, 5);
    NHN.respond(200, r -> result(1, -1016));
    long mid = balance();
    var one =
        api.post(
            "/api/v1/academy/message-sends", owner, sendTo(templateId, List.of("010-7000-0003")));
    assertThat(((Number) one.json("$.pointsReserved")).longValue()).isEqualTo(5);
    assertThat(balance()).isEqualTo(mid - 5);
    dispatcher.dispatchDue();
    assertThat(balance()).isEqualTo(mid);

    var row =
        api.get("/api/v1/platform/message-points/tenants", admin)
            .<List<Map<String, Object>>>json("$[?(@.tenantId == '" + tenantId + "')]")
            .getFirst();
    assertThat(((Map<?, ?>) row.get("prices")).get("alimtalk")).isEqualTo(5);
    assertThat(((Number) row.get("balance")).longValue()).isEqualTo(mid);
    assertThat(((Number) row.get("usedThisMonth")).longValue()).isGreaterThanOrEqualTo(6);

    var ledger = api.get("/api/v1/platform/tenants/" + tenantId + "/message-points", admin);
    assertThat((String) ledger.json("$.rows[0].type")).isEqualTo("REFUND");
    assertThat((Integer) ledger.json("$.rows[0].amount")).isEqualTo(5);
  }

  @Test
  @DisplayName("공용 알림톡을 막으면 학원 채널이 없는 학원은 알림톡을 보낼 수 없다")
  void sharedChannelBlocked() {
    String templateId = template();
    policy(false, null);
    var row =
        api.get("/api/v1/platform/message-points/tenants", admin)
            .<List<Map<String, Object>>>json("$[?(@.tenantId == '" + tenantId + "')]")
            .getFirst();
    assertThat(row.get("useSharedChannel")).isEqualTo(false);

    List<String> phones = List.of("010-7100-0001");
    var estimate =
        api.post("/api/v1/academy/message-sends/estimate", owner, sendTo(templateId, phones));
    assertThat((String) estimate.json("$.blockedReason")).isEqualTo("ALIMTALK_BLOCKED");
    long before = balance();
    var send = api.post("/api/v1/academy/message-sends", owner, sendTo(templateId, phones));
    assertThat((String) send.json("$.code")).as(send.body()).isEqualTo("INVALID_STATE");
    assertThat(balance()).isEqualTo(before);

    policy(true, null);
    var ok = api.post("/api/v1/academy/message-sends", owner, sendTo(templateId, phones));
    assertThat(ok.status()).as(ok.body()).isEqualTo(202);
  }
}
