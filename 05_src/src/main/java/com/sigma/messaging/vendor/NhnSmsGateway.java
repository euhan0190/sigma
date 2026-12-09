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
import tools.jackson.databind.node.ObjectNode;

/**
 * NHN Cloud Notification SMS v3.0 — 단문(SMS)·장문(LMS) 발송.
 *
 * <pre>
 * POST {base}/sms/v3.0/appKeys/{appKey}/sender/sms   (LMS: /sender/mms, title 필수)
 * X-Secret-Key: {secretKey}
 * { body, sendNo, recipientList: [{ recipientNo }] }
 * </pre>
 *
 * 내용이 수신자마다 다르므로 수신자별로 요청한다(등하원 알림은 1건씩 발생). 응답 header.isSuccessful=true이고
 * body.data.sendResultList[].resultCode=0이면 접수로 본다. 참고:
 * https://docs.nhncloud.com/ko/Notification/SMS/ko/api-guide/
 */
@Component
class NhnSmsGateway implements SmsGateway {

  private static final Logger log = LoggerFactory.getLogger(NhnSmsGateway.class);
  private static final JsonMapper JSON = JsonMapper.shared();

  private final String baseUrl;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  NhnSmsGateway(
      @Value("${sigma.messaging.nhn-sms-base-url:https://api-sms.cloud.toast.com}")
          String baseUrl) {
    this.baseUrl = baseUrl.replaceAll("/+$", "");
  }

  @Override
  public Alimtalk.Vendor vendor() {
    return Alimtalk.Vendor.NHN_CLOUD;
  }

  @Override
  public Alimtalk.Result sendSms(Sms.Credentials c, List<Sms.Message> messages) {
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    String requestId = null;
    String firstError = null;
    boolean anyRequestOk = false;
    for (int i = 0; i < messages.size(); i++) {
      Alimtalk.Result one = sendOne(c, messages.get(i));
      Alimtalk.RecipientResult r = one.recipients().getFirst();
      results.add(new Alimtalk.RecipientResult(i, r.accepted(), r.code(), r.message()));
      anyRequestOk |= one.requestOk();
      if (requestId == null) {
        requestId = one.requestId();
      }
      if (firstError == null) {
        firstError = one.errorMessage();
      }
    }
    return new Alimtalk.Result(anyRequestOk, requestId, results, anyRequestOk ? null : firstError);
  }

  private Alimtalk.Result sendOne(Sms.Credentials c, Sms.Message m) {
    boolean lms = "LMS".equals(Alimtalk.fallbackType(m.text()));
    ObjectNode body = JSON.createObjectNode();
    if (lms) {
      body.put("title", Sms.lmsTitle(m.text()));
    }
    body.put("body", m.text());
    body.put("sendNo", c.senderNumber());
    body.putArray("recipientList").addObject().put("recipientNo", m.phone());
    String path =
        "/sms/v3.0/appKeys/"
            + URLEncoder.encode(c.apiKey(), StandardCharsets.UTF_8)
            + (lms ? "/sender/mms" : "/sender/sms");
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(baseUrl + path))
              .timeout(Duration.ofSeconds(20))
              .header("Content-Type", "application/json;charset=UTF-8")
              .header("X-Secret-Key", c.apiSecret())
              .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      return parse(response.statusCode(), response.body());
    } catch (Exception ex) {
      log.warn("NHN Cloud 문자 요청 실패", ex);
      return Alimtalk.Result.failed(1, "대행사 접속 실패: " + ex.getClass().getSimpleName());
    }
  }

  static Alimtalk.Result parse(int status, String raw) {
    JsonNode root;
    try {
      root = JSON.readTree(raw);
    } catch (Exception ex) {
      return Alimtalk.Result.failed(1, "대행사 응답을 해석하지 못했습니다 (HTTP " + status + ")");
    }
    JsonNode header = root.path("header");
    if (status >= 300 || !header.path("isSuccessful").asBoolean(false)) {
      return Alimtalk.Result.failed(
          1,
          "NHN Cloud 문자 오류 "
              + header.path("resultCode").asString("HTTP " + status)
              + ": "
              + header.path("resultMessage").asString(""));
    }
    JsonNode data = root.path("body").path("data");
    JsonNode r = data.path("sendResultList").path(0);
    int code = r.path("resultCode").asInt(-1);
    return new Alimtalk.Result(
        true,
        data.path("requestId").asString(null),
        List.of(
            new Alimtalk.RecipientResult(
                0, code == 0, String.valueOf(code), r.path("resultMessage").asString(""))),
        null);
  }
}
