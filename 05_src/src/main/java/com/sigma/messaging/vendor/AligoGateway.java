package com.sigma.messaging.vendor;

import com.sigma.messaging.TemplateText;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 알리고(smartsms.aligo.in) — 카카오 알림톡과 문자.
 *
 * <pre>
 * 알림톡: POST {kakaoapi}/akv10/alimtalk/send/  (form) apikey, userid, senderkey, tpl_code, sender,
 *         receiver_N, recvname_N, subject_N, message_N, button_N, failover, fsubject_N, fmessage_N   (N ≤ 500)
 *         응답 { code: 0 성공, message, info: { mid, scnt, fcnt } }
 * 템플릿: POST {kakaoapi}/akv10/template/list/  senderkey, tpl_code → list[0].templtContent, templtName, buttons
 * 문자:   POST {apis}/send/  key, user_id, sender, receiver(쉼표), msg, msg_type(SMS|LMS), title
 *         응답 { result_code: 1 성공, message, msg_id, success_cnt, error_cnt }
 * </pre>
 *
 * 접속 정보: apiKey = 알리고 아이디(userid), apiSecret = 발급받은 API Key. 알림톡 본문은 카카오에 등록된 템플릿과 글자·줄바꿈까지 같아야 해서,
 * 보낼 때마다 템플릿을 조회해 변수만 바꿔 넣고 버튼도 템플릿 그대로 붙인다. 참고: https://smartsms.aligo.in/alimapi.html
 */
@Component
class AligoGateway implements AlimtalkGateway, SmsGateway {

  private static final Logger log = LoggerFactory.getLogger(AligoGateway.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  static final int MAX_PER_REQUEST = 500;

  private final String kakaoBaseUrl;
  private final String smsBaseUrl;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  AligoGateway(
      @Value("${sigma.messaging.aligo-kakao-base-url:https://kakaoapi.aligo.in}")
          String kakaoBaseUrl,
      @Value("${sigma.messaging.aligo-sms-base-url:https://apis.aligo.in}") String smsBaseUrl) {
    this.kakaoBaseUrl = kakaoBaseUrl.replaceAll("/+$", "");
    this.smsBaseUrl = smsBaseUrl.replaceAll("/+$", "");
  }

  @Override
  public Alimtalk.Vendor vendor() {
    return Alimtalk.Vendor.ALIGO;
  }

  /** 카카오에 등록된 템플릿 (본문·제목·버튼) */
  record Template(String name, String content, JsonNode buttons) {}

  @Override
  public Alimtalk.Result send(
      Alimtalk.Credentials c,
      String templateCode,
      List<Alimtalk.Message> messages,
      String idempotencyKey) {
    String sender = c.smsSenderNumber() == null ? "" : c.smsSenderNumber().replaceAll("\\D", "");
    if (sender.isEmpty()) {
      return Alimtalk.Result.failed(
          messages.size(), "알리고 알림톡은 발신번호가 필요합니다 (운영 콘솔 > 연동 설정 > 문자 발신번호)");
    }
    Template template;
    try {
      template = template(c, templateCode);
    } catch (Exception ex) {
      log.warn("알리고 템플릿 조회 실패", ex);
      return Alimtalk.Result.failed(messages.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
    }
    if (template.content() == null) {
      return Alimtalk.Result.failed(
          messages.size(), "알리고에서 템플릿 " + templateCode + "을(를) 찾지 못했습니다: " + template.name());
    }
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    String requestId = null;
    String error = null;
    boolean anyOk = false;
    for (int from = 0; from < messages.size(); from += MAX_PER_REQUEST) {
      List<Alimtalk.Message> part =
          messages.subList(from, Math.min(messages.size(), from + MAX_PER_REQUEST));
      Map<String, String> form = alimtalkForm(c, templateCode, sender, template, part);
      Alimtalk.Result r;
      try {
        r = parseAlimtalk(post(kakaoBaseUrl + "/akv10/alimtalk/send/", form), part.size());
      } catch (Exception ex) {
        log.warn("알리고 알림톡 요청 실패", ex);
        r = Alimtalk.Result.failed(part.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
      }
      for (Alimtalk.RecipientResult rr : r.recipients()) {
        results.add(
            new Alimtalk.RecipientResult(
                from + rr.index(), rr.accepted(), rr.code(), rr.message()));
      }
      anyOk |= r.requestOk();
      requestId = requestId == null ? r.requestId() : requestId;
      error = error == null ? r.errorMessage() : error;
    }
    return new Alimtalk.Result(anyOk, requestId, results, anyOk ? null : error);
  }

  static Map<String, String> alimtalkForm(
      Alimtalk.Credentials c,
      String templateCode,
      String sender,
      Template template,
      List<Alimtalk.Message> part) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("apikey", c.apiSecret());
    form.put("userid", c.apiKey());
    form.put("senderkey", c.senderKey());
    form.put("tpl_code", templateCode);
    form.put("sender", sender);
    boolean failover = c.smsFallback();
    form.put("failover", failover ? "Y" : "N");
    String subject = subject(template.name());
    String buttons = buttonJson(template.buttons());
    for (int i = 0; i < part.size(); i++) {
      Alimtalk.Message m = part.get(i);
      int n = i + 1;
      String text = text(template.content(), m);
      form.put("receiver_" + n, m.phone());
      form.put("subject_" + n, subject);
      form.put("message_" + n, text);
      if (buttons != null) {
        form.put("button_" + n, buttons);
      }
      if (failover) {
        form.put("fsubject_" + n, subject);
        form.put("fmessage_" + n, m.fallbackText() == null ? text : m.fallbackText());
      }
    }
    return form;
  }

  /** 본문: 템플릿에 변수를 넣는다. 변수가 없으면 이미 바꿔 둔 문자 대체 본문을 쓴다 */
  static String text(String templateContent, Alimtalk.Message m) {
    if (!m.variables().isEmpty() || m.fallbackText() == null) {
      return TemplateText.render(templateContent, m.variables());
    }
    return m.fallbackText();
  }

  private static String subject(String name) {
    String s = name == null || name.isBlank() ? "알림" : name.strip();
    return s.length() > 40 ? s.substring(0, 40) : s;
  }

  /**
   * 템플릿 조회 응답의 버튼을 발송 형식 {"button":[{name, linkType, linkTypeName, linkMo, linkPc, linkIos,
   * linkAnd}]}로
   */
  static String buttonJson(JsonNode buttons) {
    if (buttons == null || !buttons.isArray() || buttons.isEmpty()) {
      return null;
    }
    ObjectNode root = JSON.createObjectNode();
    ArrayNode list = root.putArray("button");
    for (JsonNode b : buttons) {
      ObjectNode o = list.addObject();
      for (String field :
          List.of("name", "linkType", "linkTypeName", "linkMo", "linkPc", "linkIos", "linkAnd")) {
        if (b.hasNonNull(field) && !b.get(field).asString("").isEmpty()) {
          o.put(field, b.get(field).asString(""));
        }
      }
    }
    return JSON.writeValueAsString(root);
  }

  Template template(Alimtalk.Credentials c, String templateCode) throws Exception {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("apikey", c.apiSecret());
    form.put("userid", c.apiKey());
    form.put("senderkey", c.senderKey());
    form.put("tpl_code", templateCode);
    return parseTemplate(post(kakaoBaseUrl + "/akv10/template/list/", form), templateCode);
  }

  /** 템플릿이 없거나 오류면 content=null, name=사유 */
  static Template parseTemplate(Response response, String templateCode) {
    JsonNode root = readJson(response.body());
    if (root == null) {
      return new Template("응답을 해석하지 못했습니다 (HTTP " + response.status() + ")", null, null);
    }
    if (root.path("code").asInt(-1) != 0) {
      return new Template(
          "오류 " + root.path("code").asString("") + ": " + root.path("message").asString(""),
          null,
          null);
    }
    for (JsonNode t : root.path("list")) {
      if (templateCode.equals(t.path("templtCode").asString(""))) {
        return new Template(
            t.path("templtName").asString(""),
            t.path("templtContent").asString(""),
            t.path("buttons"));
      }
    }
    return new Template("등록된 템플릿이 아닙니다", null, null);
  }

  static Alimtalk.Result parseAlimtalk(Response response, int count) {
    JsonNode root = readJson(response.body());
    if (root == null) {
      return Alimtalk.Result.failed(count, "대행사 응답을 해석하지 못했습니다 (HTTP " + response.status() + ")");
    }
    if (response.status() >= 300 || root.path("code").asInt(-1) != 0) {
      return Alimtalk.Result.failed(
          count,
          "알리고 오류 "
              + root.path("code").asString("HTTP " + response.status())
              + ": "
              + root.path("message").asString(""));
    }
    String mid = root.path("info").path("mid").asString(null);
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      results.add(new Alimtalk.RecipientResult(i, true, "ACCEPTED", ""));
    }
    return new Alimtalk.Result(true, mid, results, null);
  }

  // ---------------------------------------------------------------------
  // 문자 — 같은 내용끼리 묶어 한 번에 보낸다 (수신번호 쉼표 구분, 최대 1,000)
  // ---------------------------------------------------------------------
  @Override
  public Alimtalk.Result sendSms(Sms.Credentials c, List<Sms.Message> messages) {
    Map<String, List<Integer>> byText = new LinkedHashMap<>();
    for (int i = 0; i < messages.size(); i++) {
      byText.computeIfAbsent(messages.get(i).text(), k -> new ArrayList<>()).add(i);
    }
    Alimtalk.RecipientResult[] results = new Alimtalk.RecipientResult[messages.size()];
    String requestId = null;
    String error = null;
    boolean anyOk = false;
    for (Map.Entry<String, List<Integer>> e : byText.entrySet()) {
      List<Integer> all = e.getValue();
      for (int from = 0; from < all.size(); from += 1000) {
        List<Integer> idx = all.subList(from, Math.min(all.size(), from + 1000));
        StringJoiner receivers = new StringJoiner(",");
        idx.forEach(i -> receivers.add(messages.get(i).phone()));
        String text = e.getKey();
        String type = Alimtalk.fallbackType(text);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("key", c.apiSecret());
        form.put("user_id", c.apiKey());
        form.put("sender", c.senderNumber());
        form.put("receiver", receivers.toString());
        form.put("msg", text);
        form.put("msg_type", type);
        if ("LMS".equals(type)) {
          form.put("title", Sms.lmsTitle(text));
        }
        Alimtalk.Result r;
        try {
          r = parseSms(post(smsBaseUrl + "/send/", form), idx.size());
        } catch (Exception ex) {
          log.warn("알리고 문자 요청 실패", ex);
          r = Alimtalk.Result.failed(idx.size(), "대행사 접속 실패: " + ex.getClass().getSimpleName());
        }
        for (int k = 0; k < idx.size(); k++) {
          Alimtalk.RecipientResult rr = r.recipients().get(k);
          results[idx.get(k)] =
              new Alimtalk.RecipientResult(idx.get(k), rr.accepted(), rr.code(), rr.message());
        }
        anyOk |= r.requestOk();
        requestId = requestId == null ? r.requestId() : requestId;
        error = error == null ? r.errorMessage() : error;
      }
    }
    return new Alimtalk.Result(anyOk, requestId, List.of(results), anyOk ? null : error);
  }

  static Alimtalk.Result parseSms(Response response, int count) {
    JsonNode root = readJson(response.body());
    if (root == null) {
      return Alimtalk.Result.failed(count, "대행사 응답을 해석하지 못했습니다 (HTTP " + response.status() + ")");
    }
    if (response.status() >= 300 || root.path("result_code").asInt(-1) != 1) {
      return Alimtalk.Result.failed(
          count,
          "알리고 오류 "
              + root.path("result_code").asString("HTTP " + response.status())
              + ": "
              + root.path("message").asString(""));
    }
    List<Alimtalk.RecipientResult> results = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      results.add(new Alimtalk.RecipientResult(i, true, "ACCEPTED", ""));
    }
    return new Alimtalk.Result(true, root.path("msg_id").asString(null), results, null);
  }

  // ---------------------------------------------------------------------
  record Response(int status, String body) {}

  private Response post(String url, Map<String, String> form) throws Exception {
    StringJoiner body = new StringJoiner("&");
    form.forEach(
        (k, v) ->
            body.add(
                URLEncoder.encode(k, StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8)));
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    HttpResponse<String> response =
        http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    return new Response(response.statusCode(), response.body());
  }

  private static JsonNode readJson(String raw) {
    try {
      JsonNode node = JSON.readTree(raw);
      return node != null && node.isObject() ? node : null;
    } catch (Exception ex) {
      return null;
    }
  }
}
