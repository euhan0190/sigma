package com.sigma.messaging.vendor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 설정된 대행사로 알림톡을 보낸다. 1,000명 단위로 나눠 보내고 결과를 원래 순서로 합친다. */
@Component
public class AlimtalkSender {

  private final Map<Alimtalk.Vendor, AlimtalkGateway> gateways;

  AlimtalkSender(List<AlimtalkGateway> gateways) {
    this.gateways =
        gateways.stream().collect(Collectors.toMap(AlimtalkGateway::vendor, Function.identity()));
  }

  public record Batch(String requestId, Alimtalk.Result result) {}

  public List<Batch> send(
      Alimtalk.Credentials credentials,
      String templateCode,
      List<Alimtalk.Message> messages,
      String idempotencyPrefix) {
    AlimtalkGateway gateway = gateways.get(credentials.vendor());
    if (gateway == null) {
      return List.of(
          new Batch(
              null,
              Alimtalk.Result.failed(messages.size(), "지원하지 않는 대행사입니다: " + credentials.vendor())));
    }
    List<Batch> batches = new ArrayList<>();
    for (int from = 0, chunk = 0;
        from < messages.size();
        from += AlimtalkGateway.MAX_BATCH, chunk++) {
      List<Alimtalk.Message> part =
          messages.subList(from, Math.min(messages.size(), from + AlimtalkGateway.MAX_BATCH));
      Alimtalk.Result result =
          gateway.send(
              credentials,
              templateCode,
              part,
              idempotencyPrefix == null ? null : idempotencyPrefix + "-" + chunk);
      batches.add(new Batch(result.requestId(), result));
    }
    return batches;
  }
}
