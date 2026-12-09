package com.sigma.billing.invoice;

import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제선생(페이민트) 모바일 청구서 V2 API.
 *
 * <p>학원 설정에 등록한 API Key·파트너 사용자 코드(member)·파트너 매장 코드(merchant)로 청구서를 발송·파기·조회한다. 결제 완료는 콜백으로 받지만
 * 콜백에는 서명이 없으므로, 받은 내용을 믿지 않고 항상 청구서 조회 API로 상태를 다시 확인한 뒤 수납을 기록한다. 학원 데이터(RLS)를 읽으므로 트랜잭션 안에서
 * 호출한다.
 */
@Component
class PaySsam {

  static final String SANDBOX_URL = "https://sandbox.paymint.co.kr/partner";
  static final String PROVIDER = "PAYSSAM";
  private static final Logger log = LoggerFactory.getLogger(PaySsam.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter APPR_DT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
  private static final String BILL_ID_CHARS = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZ";
  private static final SecureRandom RANDOM = new SecureRandom();

  /** 호출에 필요한 학원 설정 (API Key는 복호화된 값) */
  record Config(
      String baseUrl,
      String apiKey,
      String member,
      String merchant,
      String sendType,
      String billIssuer,
      int expireDays) {

    boolean talk() {
      return "TALK".equals(sendType);
    }
  }

  /** 발송 결과: 결제선생 청구서 ID와 결제 링크 */
  record Sent(String billId, String url) {}

  private final JdbcClient jdbc;
  private final PiiCipher cipher;
  private final String publicBaseUrl;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  PaySsam(
      DataSource dataSource,
      PiiCipher cipher,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.jdbc = JdbcClient.create(dataSource);
    this.cipher = cipher;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  /** 현재 학원이 결제선생을 '사용'으로 켜고 필요한 값을 모두 넣었으면 설정을 돌려준다 */
  Optional<Config> active() {
    return jdbc
        .sql("select * from tenant_payssam_setting where enabled")
        .query()
        .listOfRows()
        .stream()
        .findFirst()
        .flatMap(this::configOf);
  }

  /** 사용 여부와 관계없이 저장된 값으로 설정을 만든다 (연결 테스트용). 값이 모자라면 빈 값 */
  Optional<Config> stored() {
    return jdbc.sql("select * from tenant_payssam_setting").query().listOfRows().stream()
        .findFirst()
        .flatMap(this::configOf);
  }

  private Optional<Config> configOf(Map<String, Object> row) {
    byte[] key = (byte[]) row.get("api_key_enc");
    String member = (String) row.get("member_code");
    String merchant = (String) row.get("merchant_code");
    String baseUrl = "PROD".equals(row.get("env")) ? (String) row.get("base_url") : SANDBOX_URL;
    if (key == null || isBlank(member) || isBlank(merchant) || isBlank(baseUrl)) {
      return Optional.empty();
    }
    return Optional.of(
        new Config(
            baseUrl.replaceAll("/+$", ""),
            cipher.decrypt(key),
            member,
            merchant,
            (String) row.get("send_type"),
            (String) row.get("bill_issuer"),
            ((Number) row.get("expire_days")).intValue()));
  }

  /** 결제 완료 콜백을 받을 주소 (학원마다 다르다) */
  String callbackUrl(UUID tenantId) {
    return publicBaseUrl + "/api/v1/webhooks/payssam/" + tenantId;
  }

  // ---------------------------------------------------------------------
  // API
  // ---------------------------------------------------------------------

  /** 하위사업장 쌤포인트 잔액 (연결 테스트) */
  int balance(Config c) {
    JsonNode data = call(c, "/read/merchant/remain_count", auth(c));
    return data.path("balance").asInt();
  }

  /**
   * 청구서 한 건을 결제선생으로 보낸다. TALK이면 결제선생이 보호자에게 알림톡을 보내고, URL이면 결제 링크만 받는다. 남은 금액으로 청구하고, 청구서에 결제선생 청구서
   * ID·금액·링크를 기록한다.
   */
  Sent send(
      Config c,
      UUID tenantId,
      Map<String, Object> inv,
      String customerName,
      String phone,
      String academy) {
    UUID invoiceId = (UUID) inv.get("id");
    long price = remaining(inv);
    String billId = newBillId();
    String digits = phone.replaceAll("\\D", "");
    LocalDate due =
        inv.get("due_date") instanceof java.sql.Date d
            ? d.toLocalDate()
            : (LocalDate) inv.get("due_date");
    LocalDate today = LocalDate.now(KST);
    LocalDate expire = today.plusDays(c.expireDays());
    if (due != null && due.isAfter(expire)) {
      expire = due;
    }
    Map<String, Object> bill = new LinkedHashMap<>();
    bill.put("billId", billId);
    bill.put("sendType", c.sendType());
    if (!isBlank(c.billIssuer())) {
      bill.put("billIssuer", c.billIssuer());
    }
    bill.put("productName", inv.get("title"));
    bill.put("price", String.valueOf(price));
    bill.put("memberName", customerName);
    bill.put("phone", digits);
    bill.put("message", academy + " · 납부기한 " + due);
    bill.put("expireDt", expire.toString());
    bill.put("hash", sha256(billId + "," + digits + "," + price));
    bill.put("callbackUrl", callbackUrl(tenantId));
    Map<String, Object> body = auth(c);
    body.put("bill", bill);
    JsonNode data = call(c, "/bill", body);
    String url = data.path("shortUrl").asString(null);
    jdbc.sql(
            """
            update invoice set payssam_bill_id = ?, payssam_price = ?, payssam_url = ?, payssam_state = 'W',
                   payssam_sent_at = now(), updated_at = now()
             where id = ?
            """)
        .params(billId, price, url, invoiceId)
        .update();
    return new Sent(billId, url);
  }

  /** 알림톡 재발송 (쌤포인트 차감) */
  void resend(Config c, Map<String, Object> inv) {
    Map<String, Object> body = auth(c);
    body.put("bill", Map.of("billId", inv.get("payssam_bill_id")));
    call(c, "/bill/resend", body);
    jdbc.sql("update invoice set payssam_sent_at = now() where id = ?")
        .param(inv.get("id"))
        .update();
  }

  /**
   * 아직 결제되지 않은 결제선생 청구서가 있으면 파기한다 (청구 취소·현장 수납 전). 먼저 조회해서 그새 결제됐으면 수납으로 기록하고 파기하지 않는다.
   *
   * @return 파기했거나 파기할 것이 없으면 true, 이미 결제돼 있어 파기하지 않았으면 false
   */
  boolean destroyIfPending(Optional<Config> config, Map<String, Object> inv) {
    if (!"W".equals(inv.get("payssam_state"))) {
      return true;
    }
    Config c =
        config.orElseThrow(
            () ->
                new BusinessException(
                    ErrorCode.INVALID_STATE,
                    "결제선생으로 보낸 청구서가 있습니다. 학원 설정 > 결제선생 연동을 켠 뒤 다시 시도하세요."));
    String now = sync(c, inv);
    if (!"W".equals(now)) {
      return !"F".equals(now);
    }
    String billId = (String) inv.get("payssam_bill_id");
    String price = String.valueOf(((Number) inv.get("payssam_price")).longValue());
    Map<String, Object> body = auth(c);
    body.put(
        "bill", Map.of("billId", billId, "price", price, "hash", sha256(billId + "," + price)));
    call(c, "/bill/destroy", body);
    jdbc.sql("update invoice set payssam_state = 'D', updated_at = now() where id = ?")
        .param(inv.get("id"))
        .update();
    return true;
  }

  /** 결제선생에서 청구서 상태를 읽어 반영하고 상태(W/F/C/D)를 돌려준다 */
  String sync(Config c, Map<String, Object> inv) {
    String billId = (String) inv.get("payssam_bill_id");
    if (billId == null) {
      return null;
    }
    Map<String, Object> body = auth(c);
    body.put("bill", Map.of("billId", billId));
    JsonNode data = call(c, "/bill/read", body);
    String state = data.path("apprState").asString("");
    UUID invoiceId = (UUID) inv.get("id");
    jdbc.sql("select id from invoice where id = ? for update")
        .param(invoiceId)
        .query()
        .listOfRows();
    switch (state) {
      case "F" -> recordPaid(invoiceId, billId, data);
      case "C" -> recordCanceled(invoiceId, billId);
      case "D", "W" ->
          jdbc.sql("update invoice set payssam_state = ?, updated_at = now() where id = ?")
              .params(state, invoiceId)
              .update();
      default -> log.warn("결제선생 청구서 {} 알 수 없는 상태: {}", billId, state);
    }
    return state;
  }

  /** 콜백으로 받은 청구서 ID의 상태를 조회해 반영한다. 모르는 청구서면 false */
  @Transactional
  public boolean syncByBillId(String billId) {
    Optional<Map<String, Object>> inv =
        jdbc
            .sql("select * from invoice where payssam_bill_id = ?")
            .param(billId)
            .query()
            .listOfRows()
            .stream()
            .findFirst();
    if (inv.isEmpty()) {
      return false;
    }
    Config c =
        stored()
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE, "결제선생 설정이 없습니다."));
    sync(c, inv.get());
    return true;
  }

  private void recordPaid(UUID invoiceId, String billId, JsonNode data) {
    Map<String, Object> inv =
        jdbc.sql("select * from invoice where id = ?").param(invoiceId).query().singleRow();
    long amount = Math.min(parseLong(data.path("apprPrice").asString("0")), remaining(inv));
    if (amount > 0 && !"CANCELED".equals(inv.get("status"))) {
      int inserted =
          jdbc.sql(
                  """
                  insert into tuition_payment (tenant_id, invoice_id, method, channel, amount, status, pg_provider, pg_tx_id, receipt_no, paid_at)
                  values (?, ?, ?, 'ONLINE', ?, 'PAID', ?, ?, ?, ?)
                  on conflict (pg_provider, pg_tx_id) where pg_tx_id is not null do nothing
                  """)
              .params(
                  inv.get("tenant_id"),
                  invoiceId,
                  method(data.path("apprPayType").asString("")),
                  amount,
                  PROVIDER,
                  billId,
                  data.path("apprNum").asString(null),
                  paidAt(data.path("apprDt").asString("")))
              .update();
      if (inserted > 0) {
        jdbc.sql(
                """
                update invoice set paid_amount = paid_amount + ?,
                       status = case when paid_amount + ? >= total_amount then 'PAID' else 'PARTIAL' end, updated_at = now()
                 where id = ?
                """)
            .params(amount, amount, invoiceId)
            .update();
      }
    }
    jdbc.sql("update invoice set payssam_state = 'F', updated_at = now() where id = ?")
        .param(invoiceId)
        .update();
  }

  /** 결제선생에서 결제가 취소됐으면 온라인 수납을 취소하고 청구서를 미납으로 되돌린다 */
  private void recordCanceled(UUID invoiceId, String billId) {
    jdbc.sql(
            """
            with canceled as (
              update tuition_payment set status = 'CANCELED', updated_at = now()
               where pg_provider = ? and pg_tx_id = ? and status = 'PAID'
              returning amount
            )
            update invoice set paid_amount = paid_amount - coalesce((select sum(amount) from canceled), 0),
                   status = case when status = 'CANCELED' then status
                                 when paid_amount - coalesce((select sum(amount) from canceled), 0) <= 0 then 'UNPAID'
                                 else 'PARTIAL' end,
                   payssam_state = 'C', updated_at = now()
             where id = ?
            """)
        .params(PROVIDER, billId, invoiceId)
        .update();
  }

  // ---------------------------------------------------------------------
  private static Map<String, Object> auth(Config c) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("apiKey", c.apiKey());
    body.put("member", c.member());
    body.put("merchant", c.merchant());
    return body;
  }

  /** POST 후 code가 0000이 아니면 결제선생 메시지로 예외. 응답의 data를 돌려준다 */
  private JsonNode call(Config c, String path, Map<String, Object> body) {
    HttpResponse<String> response;
    try {
      response =
          http.send(
              HttpRequest.newBuilder(URI.create(c.baseUrl() + path))
                  .timeout(Duration.ofSeconds(20))
                  .header("Content-Type", "application/json; charset=UTF-8")
                  .POST(
                      HttpRequest.BodyPublishers.ofString(
                          JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                  .build(),
              HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException ex) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "결제선생에 연결하지 못했습니다: " + ex.getMessage());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_ERROR, "결제선생 호출이 중단되었습니다.");
    }
    JsonNode root;
    try {
      root = JSON.readTree(response.body());
    } catch (RuntimeException ex) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR,
          "결제선생 응답을 읽지 못했습니다 (HTTP " + response.statusCode() + ").");
    }
    String code = root.path("code").asString("");
    if (!"0000".equals(code)) {
      String msg = root.path("message").asString(root.path("msg").asString("알 수 없는 오류"));
      log.info("결제선생 {} 실패: {} {}", path, code, msg);
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR,
          "결제선생: " + msg + " (" + (code.isEmpty() ? "HTTP " + response.statusCode() : code) + ")");
    }
    return root.path("data");
  }

  static long remaining(Map<String, Object> inv) {
    return ((Number) inv.get("total_amount")).longValue()
        - ((Number) inv.get("paid_amount")).longValue();
  }

  /** 결제선생 청구서 ID: 20자 이하, 파트너 안에서 중복 불가 → 무작위 18자 + 접두어 */
  static String newBillId() {
    StringBuilder sb = new StringBuilder("SG");
    for (int i = 0; i < 18; i++) {
      sb.append(BILL_ID_CHARS.charAt(RANDOM.nextInt(BILL_ID_CHARS.length())));
    }
    return sb.toString();
  }

  /** 통신 암호 키: SHA-256 (16진수 소문자) */
  static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  /** 결제수단 코드: 0 = 간편결제, 그 밖은 카드로 기록 */
  private static String method(String payType) {
    return "0".equals(payType) ? "EASY_PAY" : "CARD";
  }

  private static OffsetDateTime paidAt(String apprDt) {
    try {
      return LocalDateTime.parse(apprDt, APPR_DT).atZone(KST).toOffsetDateTime();
    } catch (RuntimeException ex) {
      return OffsetDateTime.now(KST);
    }
  }

  private static long parseLong(String s) {
    try {
      return Long.parseLong(s.replaceAll("\\D", ""));
    } catch (NumberFormatException ex) {
      return 0;
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
