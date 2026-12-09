package com.sigma.messaging.vendor;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * NHN Cloud KakaoTalk Bizmessage — 알림톡 v2.3 치환 발송.
 *
 * <pre>
 * POST {base}/alimtalk/v2.3/appkeys/{appkey}/messages
 * X-Secret-Key: {secretKey}
 * { senderKey, templateCode, recipientList: [{ recipientNo, templateParameter{}, resendParameter{} }] }
 * </pre>
 *
 * 응답 header.isSuccessful=true면 요청 접수, message.sendResults[].resultCode=0이면 수신자 접수로 본다. 참고:
 * https://docs.nhncloud.com/ko/Notification/KakaoTalk%20Bizmessage/ko/alimtalk-api-guide/
 */
@Component
class NhnCloudGateway implements AlimtalkGateway {

  private static final Logger log = LoggerFactory.getLogger(NhnCloudGateway.class);
  private static final JsonMapper JSON = JsonMapper.shared();

  private final String baseUrl;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  NhnCloudGateway(
      @Value("${sigma.messaging.nhn-base-url:https://kakaotalk-bizmessage.api.nhncloudservice.com}")
          String baseUrl) {
    this.baseUrl = baseUrl.replaceAll("/+$", "");
  }

  @Override
  public Alimtalk.Vendor vendor() {
    return Alimtalk.Vendor.NHN_CLOUD;
  }

  @Override
  public Alimtalk.Result send(
      Alimtalk.Credentials c,
      String templateCode,
      List<Alimtalk.Message> messages,
      String idempotencyKey) {
    ObjectNode body = JSON.createObjectNode();
    body.put("senderKey", c.senderKey());
    body.put("templateCode", templateCode);
    ArrayNode list = body.putArray("recipientList");
    for (Alimtalk.Message m : messages) {
      ObjectNode r = list.addObject();
      r.put("recipientNo", m.phone());
      ObjectNode params = r.putObject("templateParameter");
      m.variables().forEach(params::put);
      if (c.smsFallback()
          && c.smsSenderNumber() != null
          && !c.smsSenderNumber().isBlank()
          && m.fallbackText() != null) {
        ObjectNode resend = r.putObject("resendParameter");
        resend.put("isResend", true);
        resend.put("resendType", Alimtalk.fallbackType(m.fallbackText()));
        resend.put("resendContent", m.fallbackText());
        resend.put("resendSendNo", c.smsSenderNumber().replaceAll("\\D", ""));
      }
    }
    String path =
        "/alimtalk/v2.3/appkeys/"
            + URLEncoder.encode(c.apiKey(), StandardCharsets.UTF_8)
            + "/messages";
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json;charset=UTF-8")
            .header("X-Secret-Key", c.apiSecret())
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (idempotencyKey != null) {
      request.header("X-NC-API-IDEMPOTENCY-KEY", idempotencyKey);
    }
    try {
      HttpResponse<String> response =
          http.send(request.build(), HttpResponse.BodyHandlers.ofString());
      return parse(response.statusCode(), response.body(), messages.size());
    } catch (Exception ex) {
      log.warn("NHN Cloud 알림톡 요청 실패", ex);
      return Alimtalk.Result.failed(messages.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
    }
  }

  static Alimtalk.Result parse(int status, String raw, int count) {
    JsonNode root;
    try {
      root = JSON.readTree(raw);
    } catch (Exception ex) {
      return Alimtalk.Result.failed(count, "대행사 응답을 해석하지 못했습니다 (HTTP " + status + ")");
    }
    JsonNode header = root.path("header");
    if (status >= 300 || !header.path("isSuccessful").asBoolean(false)) {
      String error =
          "NHN Cloud 오류 "
              + header.path("resultCode").asString("HTTP " + status)
              + ": "
              + header.path("resultMessage").asString("");
      return Alimtalk.Result.failed(count, error);
    }
    JsonNode message = root.path("message");
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    JsonNode sendResults = message.path("sendResults");
    for (int i = 0; i < count; i++) {
      JsonNode r = sendResults.path(i);
      if (r.isMissingNode()) {
        results.add(new Alimtalk.RecipientResult(i, false, "NO_RESULT", "수신자 결과 없음"));
        continue;
      }
      int code = r.path("resultCode").asInt(-1);
      results.add(
          new Alimtalk.RecipientResult(
              i, code == 0, String.valueOf(code), r.path("resultMessage").asString("")));
    }
    return new Alimtalk.Result(true, message.path("requestId").asString(null), results, null);
  }
}
