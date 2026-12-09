package com.sigma.billing.invoice;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.tenant.TenantContext;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 결제선생 결제 승인 동기화 콜백 (인증 없음). 학원마다 주소가 달라 학원을 알 수 있다.
 *
 * <p>콜백에는 서명이 없으므로 본문의 결제 정보는 쓰지 않고 billId만 꺼내, 그 학원의 API Key로 청구서를 조회한 결과만 수납에 반영한다. 위조된 콜백은 조회
 * 결과가 결제완료가 아니므로 아무것도 바꾸지 못한다.
 */
@RestController
@RequestMapping("/api/v1/webhooks/payssam")
class PaySsamWebhookController {

  private static final Logger log = LoggerFactory.getLogger(PaySsamWebhookController.class);
  private static final Map<String, String> OK = Map.of("code", "0000");

  private final PaySsam paySsam;

  PaySsamWebhookController(PaySsam paySsam) {
    this.paySsam = paySsam;
  }

  @PostMapping("/{tenantId}")
  ResponseEntity<Map<String, String>> approval(
      @PathVariable UUID tenantId, @RequestBody Map<String, Object> body) {
    Object billId = body.get("billId");
    if (!(billId instanceof String id) || id.isBlank() || id.length() > 20) {
      return ResponseEntity.badRequest().body(Map.of("code", "VALIDATION_001"));
    }
    try {
      boolean known = TenantContext.call(tenantId, () -> paySsam.syncByBillId(id));
      if (!known) {
        log.warn("결제선생 콜백: 학원 {}에 없는 청구서 {}", tenantId, id);
      }
      return ResponseEntity.ok(OK);
    } catch (BusinessException ex) {
      // 조회 실패 등: 결제선생이 다시 보내도록 실패로 응답 (청구서 화면의 '결제 상태 확인'으로도 맞출 수 있다)
      log.warn("결제선생 콜백 처리 실패: 학원 {} 청구서 {}: {}", tenantId, id, ex.getMessage());
      return ResponseEntity.internalServerError().body(Map.of("code", "ERROR"));
    }
  }
}
