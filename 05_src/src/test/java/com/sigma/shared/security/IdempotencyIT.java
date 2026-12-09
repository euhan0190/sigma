package com.sigma.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.context.WebApplicationContext;

/** Idempotency-Key: 필수 API, 재요청 시 첫 결과, 다른 본문 422, 동시 요청 1회 실행 (API 규약 4.5). */
class IdempotencyIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String admin;
  private UUID tenantId;
  private String path;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    admin = api.loginToPlatform("admin", "test-admin-1234");
    tenantId =
        platformDb
            .jdbc()
            .sql("select id from tenant order by created_at limit 1")
            .query(UUID.class)
            .single();
    path = "/api/v1/platform/tenants/" + tenantId + "/message-points";
  }

  private long balance() {
    return platformDb
        .jdbc()
        .sql(
            "select coalesce((select balance_after from message_point_ledger where tenant_id = ? order by created_at desc, id desc limit 1), 0)")
        .param(tenantId)
        .query(Long.class)
        .single();
  }

  private ApiClient.Response charge(String key, int amount) {
    return api.send(
        "POST",
        path,
        admin,
        Map.of("amount", amount, "memo", "멱등 테스트"),
        key == null ? Map.of() : Map.of("Idempotency-Key", key),
        null);
  }

  @Test
  @DisplayName("필수 API에 키가 없으면 400, 같은 키로 다시 보내면 한 번만 실행되고 첫 응답을 그대로 받는다")
  void replaysFirstResult() {
    long before = balance();
    var missing = charge(null, 10);
    assertThat(missing.status()).isEqualTo(400);
    assertThat(missing.body()).contains("Idempotency-Key");
    assertThat(balance()).isEqualTo(before);

    String key = UUID.randomUUID().toString();
    var first = charge(key, 10);
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    var again = charge(key, 10);
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.body()).isEqualTo(first.body());
    assertThat(again.raw().getHeader("Idempotency-Replayed")).isEqualTo("true");
    assertThat(balance()).isEqualTo(before + 10);

    var reused = charge(key, 20);
    assertThat(reused.status()).isEqualTo(422);
    assertThat((String) reused.json("$.code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(balance()).isEqualTo(before + 10);

    // 형식이 틀린 키
    assertThat(charge("bad key!", 10).status()).isEqualTo(400);
  }

  @Test
  @DisplayName("실패한 요청은 저장하지 않아 고친 뒤 같은 키로 다시 시도할 수 있다")
  void failureIsNotStored() {
    long before = balance();
    String key = UUID.randomUUID().toString();
    var tooMuch = charge(key, (int) -(before + 1_000_000));
    assertThat(tooMuch.status()).isEqualTo(400);
    var retry = charge(key, (int) -(before + 1_000_000));
    assertThat(retry.status()).as("실패는 재생하지 않고 다시 실행한다").isEqualTo(400);
    assertThat(retry.raw().getHeader("Idempotency-Replayed")).isNull();
  }

  @Test
  @DisplayName("같은 키로 동시에 여러 번 보내도 한 번만 실행된다")
  void concurrentDoubleSubmit() throws Exception {
    long before = balance();
    String key = UUID.randomUUID().toString();
    try (var pool = Executors.newFixedThreadPool(4)) {
      var futures =
          java.util.stream.IntStream.range(0, 4)
              .mapToObj(i -> CompletableFuture.supplyAsync(() -> charge(key, 7), pool))
              .toList();
      var statuses =
          futures.stream().map(CompletableFuture::join).map(ApiClient.Response::status).toList();
      assertThat(statuses).allMatch(s -> s == 200 || s == 409);
      assertThat(statuses).contains(200);
    }
    assertThat(balance()).isEqualTo(before + 7);
  }

  @Test
  @DisplayName("본문 해시는 경로·본문이 같으면 같고 다르면 다르다")
  void hash() {
    byte[] a = "{\"x\":1}".getBytes();
    assertThat(IdempotencyFilter.hash("POST", "/p", a))
        .isEqualTo(IdempotencyFilter.hash("POST", "/p", a));
    assertThat(IdempotencyFilter.hash("POST", "/p", a))
        .isNotEqualTo(IdempotencyFilter.hash("POST", "/q", a));
  }
}
