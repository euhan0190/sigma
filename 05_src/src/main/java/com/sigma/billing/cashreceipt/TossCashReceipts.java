package com.sigma.billing.cashreceipt;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스페이먼츠 현금영수증 API (https://docs.tosspayments.com/reference#현금영수증).
 *
 * <ul>
 *   <li>인증: Basic base64("{시크릿 키}:") — API 개별 연동 키(test_sk_… / live_sk_…)
 *   <li>발급: POST /v1/cash-receipts (amount, orderId, orderName, type 소득공제|지출증빙,
 *       customerIdentityNumber)
 *   <li>취소: POST /v1/cash-receipts/{receiptKey}/cancel (amount 없으면 전액)
 *   <li>조회: GET /v1/cash-receipts?requestDate=yyyy-MM-dd — 발급 승인 여부는 요청 1~2일 뒤 확정된다
 * </ul>
 *
 * 현금영수증 가맹점이면 토스페이먼츠로 결제하지 않은 현금 거래도 발급·취소할 수 있다. 테스트 키로 부르면 국세청에 실제로 발급되지 않는다.
 */
@Component
class TossCashReceipts {

  static final String DEFAULT_BASE_URL = "https://api.tosspayments.com";
  private static final Logger log = LoggerFactory.getLogger(TossCashReceipts.class);
  private static final JsonMapper JSON = JsonMapper.shared();

  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private volatile String baseUrl;

  TossCashReceipts(@Value("${sigma.toss.api-base-url:" + DEFAULT_BASE_URL + "}") String baseUrl) {
    this.baseUrl = baseUrl.replaceAll("/+$", "");
  }

  /** 테스트에서 가짜 토스 서버로 돌릴 때만 쓴다 */
  void baseUrl(String url) {
    this.baseUrl = url.replaceAll("/+$", "");
  }

  static boolean isTestKey(String secretKey) {
    return secretKey.startsWith("test_");
  }

  JsonNode issue(
      String secretKey,
      String orderId,
      String orderName,
      long amount,
      String type,
      String identity) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount);
    body.put("orderId", orderId);
    body.put("orderName", orderName);
    body.put("type", type);
    body.put("customerIdentityNumber", identity);
    return call(secretKey, "POST", "/v1/cash-receipts", body, orderId);
  }

  JsonNode cancel(String secretKey, String receiptKey, Long amount, String idempotencyKey) {
    Map<String, Object> body = new LinkedHashMap<>();
    if (amount != null) {
      body.put("amount", amount);
    }
    return call(
        secretKey, "POST", "/v1/cash-receipts/" + receiptKey + "/cancel", body, idempotencyKey);
  }

  /** 그날 요청한 발급·취소 내역 (최대 10000건) */
  JsonNode list(String secretKey, LocalDate requestDate) {
    return call(
        secretKey, "GET", "/v1/cash-receipts?limit=10000&requestDate=" + requestDate, null, null);
  }

  private JsonNode call(
      String secretKey, String method, String path, Map<String, Object> body, String idem) {
    String auth =
        Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));
    HttpRequest.Builder req =
        HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", "Basic " + auth)
            .header("Content-Type", "application/json");
    if (idem != null) {
      req.header("Idempotency-Key", idem);
    }
    if ("POST".equals(method)) {
      req.POST(
          HttpRequest.BodyPublishers.ofString(
              JSON.writeValueAsString(body == null ? Map.of() : body), StandardCharsets.UTF_8));
    } else {
      req.GET();
    }
    HttpResponse<String> response;
    try {
      response = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException ex) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "토스페이먼츠에 연결하지 못했습니다: " + ex.getMessage());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_ERROR, "토스페이먼츠 호출이 중단되었습니다.");
    }
    JsonNode root;
    try {
      root =
          JSON.readTree(
              response.body() == null || response.body().isBlank() ? "{}" : response.body());
    } catch (RuntimeException ex) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR,
          "토스페이먼츠 응답을 읽지 못했습니다 (HTTP " + response.statusCode() + ").");
    }
    if (response.statusCode() / 100 != 2) {
      String code = root.path("code").asString("HTTP_" + response.statusCode());
      String msg = root.path("message").asString("알 수 없는 오류");
      log.info("토스페이먼츠 {} {} 실패: {} {}", method, path, code, msg);
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "토스페이먼츠: " + msg + " (" + code + ")");
    }
    return root;
  }
}
