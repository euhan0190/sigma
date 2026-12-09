package com.sigma.messaging.vendor;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 솔라피(SOLAPI) — 알림톡(ATA) 다건 발송.
 *
 * <pre>
 * POST {base}/messages/v4/send-many/detail
 * Authorization: HMAC-SHA256 apiKey={key}, date={ISO 8601}, salt={랜덤}, signature={hex(HMAC-SHA256(secret, date+salt))}
 * { messages: [{ to, from, kakaoOptions: { pfId, templateId, variables{"#{변수}": 값}, disableSms } }] }
 * </pre>
 *
 * 문자(SMS·LMS)도 같은 API로 보낸다(kakaoOptions 없이 to·from·text, 길이에 따라 솔라피가 SMS/LMS를 고른다).
 *
 * <p>응답의 failedMessageList에 있는 수신자는 실패, 나머지는 접수로 본다. 참고:
 * https://solapi.com/developers/api/authentication-api-key
 */
@Component
class SolapiGateway implements AlimtalkGateway, SmsGateway {

  private static final Logger log = LoggerFactory.getLogger(SolapiGateway.class);
  private static final JsonMapper JSON = JsonMapper.shared();

  private final String baseUrl;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final SecureRandom random = new SecureRandom();

  SolapiGateway(
      @Value("${sigma.messaging.solapi-base-url:https://api.solapi.com}") String baseUrl) {
    this.baseUrl = baseUrl.replaceAll("/+$", "");
  }

  @Override
  public Alimtalk.Vendor vendor() {
    return Alimtalk.Vendor.SOLAPI;
  }

  @Override
  public Alimtalk.Result send(
      Alimtalk.Credentials c,
      String templateCode,
      List<Alimtalk.Message> messages,
      String idempotencyKey) {
    ObjectNode body = JSON.createObjectNode();
    ArrayNode list = body.putArray("messages");
    for (Alimtalk.Message m : messages) {
      ObjectNode msg = list.addObject();
      msg.put("to", m.phone());
      if (c.smsSenderNumber() != null && !c.smsSenderNumber().isBlank()) {
        msg.put("from", c.smsSenderNumber().replaceAll("\\D", ""));
      }
      if (m.fallbackText() != null) {
        msg.put("text", m.fallbackText());
      }
      ObjectNode kakao = msg.putObject("kakaoOptions");
      kakao.put("pfId", c.senderKey());
      kakao.put("templateId", templateCode);
      ObjectNode vars = kakao.putObject("variables");
      m.variables().forEach((k, v) -> vars.put("#{" + k + "}", v));
      kakao.put("disableSms", !c.smsFallback());
    }
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(baseUrl + "/messages/v4/send-many/detail"))
              .timeout(Duration.ofSeconds(20))
              .header("Content-Type", "application/json")
              .header("Authorization", authorization(c.apiKey(), c.apiSecret()))
              .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      return parse(response.statusCode(), response.body(), messages);
    } catch (Exception ex) {
      log.warn("솔라피 알림톡 요청 실패", ex);
      return Alimtalk.Result.failed(messages.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
    }
  }

  @Override
  public Alimtalk.Result sendSms(Sms.Credentials c, List<Sms.Message> messages) {
    ObjectNode body = JSON.createObjectNode();
    ArrayNode list = body.putArray("messages");
    for (Sms.Message m : messages) {
      ObjectNode msg = list.addObject();
      msg.put("to", m.phone());
      msg.put("from", c.senderNumber());
      msg.put("text", m.text());
    }
    List<Alimtalk.Message> targets =
        messages.stream().map(m -> new Alimtalk.Message(m.phone(), Map.of(), m.text())).toList();
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(baseUrl + "/messages/v4/send-many/detail"))
              .timeout(Duration.ofSeconds(20))
              .header("Content-Type", "application/json")
              .header("Authorization", authorization(c.apiKey(), c.apiSecret()))
              .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      return parse(response.statusCode(), response.body(), targets);
    } catch (Exception ex) {
      log.warn("솔라피 문자 요청 실패", ex);
      return Alimtalk.Result.failed(messages.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
    }
  }

  String authorization(String apiKey, String apiSecret) throws Exception {
    String date = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    byte[] saltBytes = new byte[16];
    random.nextBytes(saltBytes);
    String salt = HexFormat.of().formatHex(saltBytes);
    return "HMAC-SHA256 apiKey="
        + apiKey
        + ", date="
        + date
        + ", salt="
        + salt
        + ", signature="
        + sign(apiSecret, date + salt);
  }

  static String sign(String secret, String data) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
  }

  static Alimtalk.Result parse(int status, String raw, List<Alimtalk.Message> messages) {
    JsonNode root;
    try {
      root = JSON.readTree(raw);
    } catch (Exception ex) {
      return Alimtalk.Result.failed(messages.size(), "대행사 응답을 해석하지 못했습니다 (HTTP " + status + ")");
    }
    if (status >= 300) {
      return Alimtalk.Result.failed(
          messages.size(),
          "솔라피 오류 "
              + root.path("errorCode").asString("HTTP " + status)
              + ": "
              + root.path("errorMessage").asString(""));
    }
    Map<String, JsonNode> failed = new HashMap<>();
    for (JsonNode f : root.path("failedMessageList")) {
      failed.put(f.path("to").asString(""), f);
    }
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    for (int i = 0; i < messages.size(); i++) {
      JsonNode f = failed.get(messages.get(i).phone());
      results.add(
          f == null
              ? new Alimtalk.RecipientResult(i, true, "ACCEPTED", "")
              : new Alimtalk.RecipientResult(
                  i,
                  false,
                  f.path("statusCode").asString("FAILED"),
                  f.path("statusMessage").asString("")));
    }
    return new Alimtalk.Result(
        true, root.path("groupInfo").path("groupId").asString(null), results, null);
  }
}
