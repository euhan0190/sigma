package com.sigma.subscription;

import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 개발·테스트용 가짜 결제사. 돈이 오가지 않는다. {@code sigma.subscription.gateway=fake}일 때만 켜진다.
 *
 * <ul>
 *   <li>빌링키가 {@code fake-}로 시작하면 유효, 끝 4자리를 카드 번호처럼 보인다
 *   <li>{@code fake-fail}로 시작하는 빌링키는 결제가 항상 실패한다 (한도 초과)
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "sigma.subscription.gateway", havingValue = "fake")
class FakeBillingGateway implements BillingGateway {

  @Override
  public String name() {
    return "fake";
  }

  @Override
  public Optional<String> lookup(String billingKey) {
    if (billingKey == null || !billingKey.startsWith("fake-")) {
      return Optional.empty();
    }
    String tail =
        billingKey.length() >= 4 ? billingKey.substring(billingKey.length() - 4) : billingKey;
    return Optional.of("테스트카드 ****" + tail);
  }

  @Override
  public ChargeResult charge(String billingKey, String paymentId, long amount, String orderName) {
    if (billingKey.startsWith("fake-fail")) {
      return ChargeResult.failed("LIMIT_EXCEEDED", "한도 초과 (테스트 카드)");
    }
    return ChargeResult.ok("fake-tx-" + UUID.nameUUIDFromBytes(paymentId.getBytes()));
  }
}
