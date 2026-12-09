package com.sigma.subscription;

import java.util.Optional;

/**
 * 구독료 정기결제 결제사(PG) 어댑터 (NFR-INT-004). 결제사는 아직 정하지 않았다(CL-002: 포트원 V2 제안).
 *
 * <p>카드 정보는 받지 않는다. 화면이 결제사 SDK로 빌링키를 발급받아 넘기고, 서버는 빌링키로만 결제한다 (NFR-SEC-005).
 */
public interface BillingGateway {

  /** 설정 값 {@code sigma.subscription.gateway}의 이름 (예: fake, portone) */
  String name();

  /** 빌링키가 유효하면 화면에 보일 카드 표시(예: 신한 ****1234) */
  Optional<String> lookup(String billingKey);

  /**
   * 빌링키로 결제한다. 같은 paymentId로 다시 부르면 결제사가 중복 결제하지 않아야 한다(멱등).
   *
   * @param paymentId 우리 쪽 결제 ID (구독 청구서 + 시도 번호)
   */
  ChargeResult charge(String billingKey, String paymentId, long amount, String orderName);

  record ChargeResult(boolean success, String txId, String failureCode, String failureMessage) {
    public static ChargeResult ok(String txId) {
      return new ChargeResult(true, txId, null, null);
    }

    public static ChargeResult failed(String code, String message) {
      return new ChargeResult(false, null, code, message);
    }
  }
}
