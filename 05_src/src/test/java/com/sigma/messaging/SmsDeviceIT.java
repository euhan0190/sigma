package com.sigma.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * 휴대폰 문자: 학원 설정에서 연결 키 발급 → 앱이 연결(1회용) → 발송 방식 '학원 휴대폰' → 자동 문자가 포인트 없이 휴대폰 큐로 → 앱이 가져가 보내고 결과 보고 →
 * 연결 해제하면 토큰 무효·대행사로 되돌림. APK 내려받기.
 */
class SmsDeviceIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  private static final String SETTINGS = "/api/v1/academy/settings/sms-device";

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;
  @Autowired AutoMessages autoMessages;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  /** 데모 학원을 함께 쓰는 다른 테스트의 문자가 휴대폰 큐로 가지 않도록 되돌린다 */
  @AfterEach
  void tearDown() {
    platformDb.jdbc().sql("update tenant_sms_device_setting set sms_route = 'VENDOR'").update();
    platformDb.jdbc().sql("delete from sms_device").update();
    while (dispatcher.dispatchDue() > 0) {
      // 큐가 빌 때까지
    }
  }

  private ApiClient.Response device(String path, String token, Object body) {
    return api.send(
        "POST",
        "/api/v1/sms-device" + path,
        null,
        body,
        token == null ? Map.of() : Map.of("X-Device-Token", token),
        null);
  }

  @Test
  @DisplayName("휴대폰 문자: 연결 키(1회용) → 휴대폰 경로 문자는 포인트 없이 앱이 가져가 보내고 결과 보고 → 연결 해제")
  void deviceFlow() {
    var initial = api.get(SETTINGS, owner);
    assertThat(initial.status()).as(initial.body()).isEqualTo(200);
    assertThat((String) initial.json("$.route")).isEqualTo("VENDOR");

    // 휴대폰 없이 휴대폰 방식은 고를 수 없다
    var noDevice = api.put(SETTINGS, owner, Map.of("route", "DEVICE", "dailyLimit", 300));
    assertThat(noDevice.status()).as(noDevice.body()).isEqualTo(400);

    var keyRes = api.post(SETTINGS + "/pairing-key", owner, Map.of());
    assertThat(keyRes.status()).as(keyRes.body()).isEqualTo(200);
    String key = keyRes.json("$.key");
    assertThat(key).matches("[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}");

    var wrong = device("/pair", null, Map.of("key", "AAAA-BBBB", "name", "x"));
    assertThat(wrong.status()).isEqualTo(400);
    assertThat(wrong.body()).contains("PAIRING_KEY_INVALID");

    // 소문자·하이픈 없이 넣어도 된다
    var paired =
        device(
            "/pair",
            null,
            Map.of(
                "key",
                key.toLowerCase().replace("-", ""),
                "name",
                "원장실 휴대폰",
                "model",
                "samsung SM-TEST",
                "appVersion",
                "1.0.0"));
    assertThat(paired.status()).as(paired.body()).isEqualTo(200);
    String token = paired.json("$.token");
    UUID deviceId = UUID.fromString(paired.json("$.deviceId"));
    assertThat((String) paired.json("$.deviceName")).isEqualTo("원장실 휴대폰");

    // 키는 한 번만
    assertThat(device("/pair", null, Map.of("key", key)).status()).isEqualTo(400);

    var saved = api.put(SETTINGS, owner, Map.of("route", "DEVICE", "dailyLimit", 300));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((String) saved.json("$.route")).isEqualTo("DEVICE");
    assertThat((Integer) saved.json("$.devices.length()")).isEqualTo(1);

    UUID tenantId =
        platformDb
            .jdbc()
            .sql("select tenant_id from sms_device where id = ?")
            .param(deviceId)
            .query(UUID.class)
            .single();
    long pointsBefore = points(tenantId);

    var result =
        inTenant(
            tenantId,
            () ->
                autoMessages.enqueue(
                    tenantId,
                    null,
                    new AutoMessages.Request(
                        "TEST",
                        AutoMessages.Channel.SMS,
                        null,
                        "휴대폰 문자 테스트",
                        "테스트",
                        "#{학생명} 학생이 등원했습니다.",
                        Map.of("학생명", "홍길동"),
                        new AutoMessages.Recipient(null, null, "01099998888", null))));
    assertThat(result.queued()).as(result.skipReason()).isTrue();
    assertThat(points(tenantId)).as("휴대폰 발송은 포인트를 쓰지 않는다").isEqualTo(pointsBefore);

    // 대행사로 보내지 않고 휴대폰 큐로
    dispatcher.dispatchDue();
    Map<String, Object> send = sendRow(result.sendId());
    assertThat(send.get("status")).isEqualTo("SENDING");
    assertThat(send.get("vendor")).isEqualTo("DEVICE");

    var sync =
        device("/sync", token, Map.of("battery", 81, "charging", true, "appVersion", "1.0.0"));
    assertThat(sync.status()).as(sync.body()).isEqualTo(200);
    assertThat((String) sync.json("$.route")).isEqualTo("DEVICE");
    List<Map<String, Object>> jobs = sync.json("$.jobs");
    assertThat(jobs).hasSize(1);
    assertThat(jobs.getFirst().get("phone")).isEqualTo("01099998888");
    assertThat(jobs.getFirst().get("text")).isEqualTo("홍길동 학생이 등원했습니다.");
    String jobId = (String) jobs.getFirst().get("id");

    // 가져간 문자는 결과가 올 때까지 다시 주지 않는다
    List<Object> again = device("/sync", token, Map.of()).json("$.jobs");
    assertThat(again).isEmpty();

    var reported =
        device("/sync", token, Map.of("results", List.of(Map.of("id", jobId, "ok", true))));
    assertThat(reported.status()).as(reported.body()).isEqualTo(200);
    assertThat((Integer) reported.json("$.sentToday")).isEqualTo(1);
    send = sendRow(result.sendId());
    assertThat(send.get("status")).isEqualTo("DONE");
    assertThat(((Number) send.get("success_count")).intValue()).isEqualTo(1);
    assertThat(((Number) send.get("points_used")).intValue()).isZero();

    var view = api.get(SETTINGS, owner);
    assertThat((Boolean) view.json("$.devices[0].online")).isTrue();
    assertThat((Integer) view.json("$.devices[0].sentToday")).isEqualTo(1);
    assertThat((Integer) view.json("$.devices[0].battery")).isEqualTo(81);

    // 잘못된 토큰
    assertThat(device("/sync", "not-a-token", Map.of()).status()).isEqualTo(401);

    // 학원 설정에서 연결 해제 → 토큰 무효, 사용할 휴대폰이 없으니 대행사로 되돌림
    var deleted = api.delete(SETTINGS + "/devices/" + deviceId, owner);
    assertThat(deleted.status()).as(deleted.body()).isEqualTo(200);
    assertThat((String) deleted.json("$.route")).isEqualTo("VENDOR");
    var revoked = device("/sync", token, Map.of());
    assertThat(revoked.status()).isEqualTo(401);
    assertThat(revoked.body()).contains("DEVICE_REVOKED");
  }

  @Test
  @DisplayName("문자 발송 화면: 휴대폰 방식이면 직접 쓴 문자가 포인트 없이 휴대폰 큐로, 예약 취소도 포인트를 돌려주지 않는다")
  void manualSmsViaDevice() {
    String key = api.post(SETTINGS + "/pairing-key", owner, Map.of()).json("$.key");
    var paired = device("/pair", null, Map.of("key", key, "name", "원장실 휴대폰"));
    assertThat(paired.status()).as(paired.body()).isEqualTo(200);
    String token = paired.json("$.token");
    UUID deviceId = UUID.fromString(paired.json("$.deviceId"));
    UUID tenantId =
        platformDb
            .jdbc()
            .sql("select tenant_id from sms_device where id = ?")
            .param(deviceId)
            .query(UUID.class)
            .single();
    assertThat(api.put(SETTINGS, owner, Map.of("route", "DEVICE", "dailyLimit", 300)).status())
        .isEqualTo(200);
    long pointsBefore = points(tenantId);

    Map<String, Object> request =
        Map.of(
            "channel",
            "SMS",
            "content",
            "[#{학원명}] 내일은 #{요일} 휴원합니다.",
            "variables",
            Map.of("요일", "토요일"),
            "recipients",
            Map.of("scope", "PHONES", "phones", List.of("010-7777-1111", "01077771111", "02-123")));
    var estimate = api.post("/api/v1/academy/message-sends/estimate", owner, request);
    assertThat(estimate.status()).as(estimate.body()).isEqualTo(200);
    assertThat((String) estimate.json("$.route")).isEqualTo("DEVICE");
    assertThat((Integer) estimate.json("$.recipients")).as("같은 번호는 한 번만").isEqualTo(1);
    assertThat((Integer) estimate.json("$.excluded")).isEqualTo(1);
    assertThat((Integer) estimate.json("$.points")).isZero();

    var sent = api.post("/api/v1/academy/message-sends", owner, request);
    assertThat(sent.status()).as(sent.body()).isEqualTo(202);
    UUID sendId = UUID.fromString(sent.json("$.id"));
    assertThat(points(tenantId)).isEqualTo(pointsBefore);
    Map<String, Object> row = sendRow(sendId);
    assertThat(row.get("channel")).isEqualTo("SMS");
    assertThat(row.get("route")).isEqualTo("DEVICE");
    assertThat(row.get("trigger_type")).isEqualTo("MANUAL");

    dispatcher.dispatchDue();
    List<Map<String, Object>> jobs = device("/sync", token, Map.of()).json("$.jobs");
    assertThat(jobs).hasSize(1);
    assertThat(jobs.getFirst().get("phone")).isEqualTo("01077771111");
    assertThat((String) jobs.getFirst().get("text")).endsWith("] 내일은 토요일 휴원합니다.");
    var reported =
        device(
            "/sync",
            token,
            Map.of("results", List.of(Map.of("id", jobs.getFirst().get("id"), "ok", true))));
    assertThat(reported.status()).as(reported.body()).isEqualTo(200);
    assertThat(sendRow(sendId).get("status")).isEqualTo("DONE");

    // 예약한 휴대폰 문자를 취소해도 차감한 포인트가 없으니 돌려주지 않는다
    var reserved =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of(
                "channel",
                "SMS",
                "content",
                "예약 문자",
                "recipients",
                Map.of("scope", "PHONES", "phones", List.of("01077772222")),
                "scheduledAt",
                java.time.Instant.now().plusSeconds(3600).toString()));
    assertThat(reserved.status()).as(reserved.body()).isEqualTo(202);
    var canceled =
        api.post(
            "/api/v1/academy/message-sends/" + reserved.json("$.id") + "/cancel", owner, Map.of());
    assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
    assertThat(points(tenantId)).isEqualTo(pointsBefore);

    // 내용 없이 문자는 보낼 수 없다
    var empty =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of(
                "channel",
                "SMS",
                "recipients",
                Map.of("scope", "PHONES", "phones", List.of("01077771111"))));
    assertThat(empty.status()).isEqualTo(400);
  }

  @Test
  @DisplayName(
      "휴대폰 일시 오류(코드 113)는 서버가 간격을 늘려 가며 새 ID로 5번까지 다시 나눠 주고, 끝내 실패하면 발송 이력에서 실패 수신자만 한 번 재발송")
  void deviceRetryAndResend() {
    String key = api.post(SETTINGS + "/pairing-key", owner, Map.of()).json("$.key");
    var paired = device("/pair", null, Map.of("key", key, "name", "키오스크 태블릿"));
    assertThat(paired.status()).as(paired.body()).isEqualTo(200);
    String token = paired.json("$.token");
    assertThat(api.put(SETTINGS, owner, Map.of("route", "DEVICE", "dailyLimit", 300)).status())
        .isEqualTo(200);
    var sent =
        api.post(
            "/api/v1/academy/message-sends",
            owner,
            Map.of(
                "channel",
                "SMS",
                "content",
                "재시도 확인 문자",
                "recipients",
                Map.of("scope", "PHONES", "phones", List.of("01077773333"))));
    assertThat(sent.status()).as(sent.body()).isEqualTo(202);
    UUID sendId = UUID.fromString(sent.json("$.id"));
    dispatcher.dispatchDue();

    java.util.Set<Object> ids = new java.util.HashSet<>();
    int maxRetries = 5;
    for (int attempt = 0; attempt <= maxRetries; attempt++) {
      // 다시 나눠 주기까지 기다리는 대신 가져간 시각을 앞당긴다
      platformDb
          .jdbc()
          .sql(
              "update message_recipient set claimed_at = now() - interval '11 minutes' where message_send_id = ? and claimed_at is not null")
          .param(sendId)
          .update();
      List<Map<String, Object>> jobs = device("/sync", token, Map.of()).json("$.jobs");
      assertThat(jobs).as("시도 " + (attempt + 1)).hasSize(1);
      assertThat(jobs.getFirst().get("phone")).isEqualTo("01077773333");
      assertThat(ids.add(jobs.getFirst().get("id"))).as("다시 나눠 줄 때마다 새 ID").isTrue();
      var reported =
          device(
              "/sync",
              token,
              Map.of(
                  "results",
                  List.of(
                      Map.of(
                          "id",
                          jobs.getFirst().get("id"),
                          "ok",
                          false,
                          "error",
                          "통신사 발송 실패 (코드 113)"))));
      assertThat(reported.status()).as(reported.body()).isEqualTo(200);
      List<Map<String, Object>> immediate = reported.json("$.jobs");
      assertThat(immediate).as("재시도 간격(10초~3분)이 지나기 전에는 다시 나눠 주지 않는다").isEmpty();
      assertThat(sendRow(sendId).get("status"))
          .isEqualTo(attempt < maxRetries ? "SENDING" : "FAILED");
    }
    assertThat(
            platformDb
                .jdbc()
                .sql("select max(device_retries) from message_recipient where message_send_id = ?")
                .param(sendId)
                .query(Integer.class)
                .single())
        .isEqualTo(maxRetries);

    // 실패 수신자만 재발송 (한 번만)
    var resent = api.post("/api/v1/academy/message-sends/" + sendId + "/resend", owner, Map.of());
    assertThat(resent.status()).as(resent.body()).isEqualTo(202);
    UUID resendId = UUID.fromString(resent.json("$.id"));
    assertThat((Integer) resent.json("$.totalCount")).isEqualTo(1);
    assertThat(sendRow(resendId).get("route")).isEqualTo("DEVICE");
    assertThat(
            api.post("/api/v1/academy/message-sends/" + sendId + "/resend", owner, Map.of())
                .status())
        .isGreaterThanOrEqualTo(400);
    List<Map<String, Object>> history =
        JsonPath.read(
            api.get("/api/v1/academy/message-sends", owner).body(),
            "$[?(@.id == '" + sendId + "')]");
    assertThat(history.getFirst().get("resendable")).isEqualTo(false);
    assertThat(history.getFirst().get("resentId")).isEqualTo(resendId.toString());

    dispatcher.dispatchDue();
    List<Map<String, Object>> jobs = device("/sync", token, Map.of()).json("$.jobs");
    assertThat(jobs).hasSize(1);
    assertThat(jobs.getFirst().get("phone")).isEqualTo("01077773333");
    device(
        "/sync",
        token,
        Map.of("results", List.of(Map.of("id", jobs.getFirst().get("id"), "ok", true))));
    assertThat(sendRow(resendId).get("status")).isEqualTo("DONE");
  }

  @Test
  @DisplayName("앱 내려받기: 로그인 없이 APK와 버전 정보를 받는다")
  void apkDownload() {
    var info = api.get("/api/v1/public/sms-app/info", null);
    assertThat(info.status()).isEqualTo(200);
    assertThat((Boolean) info.json("$.available")).isTrue();
    assertThat((String) info.json("$.versionName")).isNotBlank();

    var apk = api.get("/api/v1/public/sms-app/sigma-sms.apk", null);
    assertThat(apk.status()).isEqualTo(200);
    assertThat(apk.raw().getContentType()).startsWith("application/vnd.android.package-archive");
    assertThat(apk.raw().getHeader("Content-Disposition")).contains("sigma-sms.apk");
    assertThat(apk.raw().getContentAsByteArray()).startsWith((byte) 'P', (byte) 'K');
  }

  private long points(UUID tenantId) {
    return platformDb
        .jdbc()
        .sql(
            "select coalesce((select balance_after from message_point_ledger where tenant_id = ? order by created_at desc, id desc limit 1), 0)")
        .param(tenantId)
        .query(Long.class)
        .single();
  }

  private Map<String, Object> sendRow(UUID id) {
    return platformDb
        .jdbc()
        .sql("select * from message_send where id = ?")
        .param(id)
        .query()
        .singleRow();
  }
}
