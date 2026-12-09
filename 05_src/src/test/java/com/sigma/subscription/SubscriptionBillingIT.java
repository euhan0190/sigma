package com.sigma.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.CapturingMailSender;
import com.sigma.support.IntegrationTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/**
 * 구독 정기결제 상태 흐름 (FR-PA-013, 014): 가짜 결제사로 체험 종료·갱신·실패 재시도(1·3·7일)·정지·복구를 검증한다.
 *
 * <p>배치는 실제 시각 기준으로 모든 학원을 처리하므로, 다른 테스트 학원이 걸리지 않게 이 테스트 학원의 기간을 과거로 옮겨 검증한다.
 */
@TestPropertySource(
    properties = {"sigma.subscription.gateway=fake", "sigma.subscription.billing.enabled=true"})
class SubscriptionBillingIT extends IntegrationTestSupport {

  private static final String BILLING = "/api/v1/academy/subscription/billing";
  private static final String METHOD = "/api/v1/academy/subscription/payment-method";

  @Autowired WebApplicationContext context;
  @Autowired CapturingMailSender mail;
  @Autowired SubscriptionBilling billing;

  private ApiClient api;
  private String owner;
  private UUID tenantId;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String email = "sub-" + suffix + "@test.example";
    var verification =
        api.post(
            "/api/v1/public/signup/verification",
            null,
            Map.of("channel", "EMAIL", "target", email));
    List<String> termIds =
        api.get("/api/v1/public/terms", null).json("$[?(@.required == true)].id");
    var signup =
        api.post(
            "/api/v1/public/signup",
            null,
            Map.of(
                "verificationId",
                verification.json("$.verificationId"),
                "verificationCode",
                mail.lastCodeFor(email),
                "loginId",
                "sub" + suffix,
                "password",
                "secret-1234-ab",
                "name",
                "구독원장",
                "email",
                email,
                "academy",
                Map.of("name", "구독학원 " + suffix),
                "agreements",
                termIds.stream().map(id -> Map.of("termsId", id, "agreed", true)).toList()));
    assertThat(signup.status()).as(signup.body()).isEqualTo(201);
    owner = signup.json("$.accessToken");
    tenantId = UUID.fromString(api.get("/api/v1/auth/me", owner).json("$.tenant.id"));
  }

  /** 이 학원 구독의 현재 기간 끝을 옮긴다 (갱신일·체험 종료일이 지난 것처럼) */
  private void periodEndsAt(Instant end) {
    platformDb
        .jdbc()
        .sql(
            "update subscription set current_period_end = ? where tenant_id = ? and status <> 'CANCELED'")
        .params(java.sql.Timestamp.from(end), tenantId)
        .update();
  }

  private String status() {
    return platformDb
        .jdbc()
        .sql(
            "select s.status || '/' || t.status from subscription s join tenant t on t.id = s.tenant_id where s.tenant_id = ? order by s.created_at desc limit 1")
        .param(tenantId)
        .query(String.class)
        .single();
  }

  private ApiClient.Response register(String key) {
    return api.put(METHOD, owner, Map.of("billingKey", key));
  }

  private ApiClient.Response addStudent() {
    return api.post(
        "/api/v1/academy/students",
        owner,
        Map.of("name", "학생" + System.nanoTime() % 10000, "grade", "중1"));
  }

  @Test
  @DisplayName("체험이 끝났는데 결제수단이 없으면 정지(조회만) → 결제수단을 등록하면 바로 결제되고 이용 중으로 복구")
  void trialEndsWithoutCardThenRecovers() {
    var view = api.get(BILLING, owner);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    assertThat((String) view.json("$.gateway")).isEqualTo("fake");
    assertThat((String) view.json("$.status")).isEqualTo("TRIAL");

    periodEndsAt(Instant.now().minus(Duration.ofMinutes(1)));
    billing.runDue(Instant.now());
    assertThat(status()).isEqualTo("SUSPENDED/SUSPENDED");
    var blocked = addStudent();
    assertThat(blocked.status()).isEqualTo(403);
    assertThat((String) blocked.json("$.code")).isEqualTo("TENANT_SUSPENDED");
    assertThat(api.get("/api/v1/academy/students", owner).status()).as("조회는 된다").isEqualTo(200);

    assertThat(register("not-a-key").status()).isEqualTo(400);
    var registered = register("fake-ok-1234");
    assertThat(registered.status()).as(registered.body()).isEqualTo(200);
    assertThat((String) registered.json("$.cardDisplay")).isEqualTo("테스트카드 ****1234");
    assertThat((String) registered.json("$.status")).isEqualTo("ACTIVE");
    assertThat(status()).isEqualTo("ACTIVE/ACTIVE");
    assertThat(addStudent().status()).isEqualTo(201);

    Map<String, Object> inv =
        platformDb
            .jdbc()
            .sql(
                "select supply_amount, vat_amount, total_amount, status from subscription_invoice where tenant_id = ?")
            .param(tenantId)
            .query()
            .singleRow();
    assertThat(inv.get("status")).isEqualTo("PAID");
    long supply = ((Number) inv.get("supply_amount")).longValue();
    assertThat(((Number) inv.get("total_amount")).longValue())
        .isEqualTo(supply + Math.round(supply * 0.1));
    // 빌링키는 암호화해 저장한다
    byte[] stored =
        platformDb
            .jdbc()
            .sql(
                "select billing_key_enc from subscription where tenant_id = ? and status <> 'CANCELED'")
            .param(tenantId)
            .query(byte[].class)
            .single();
    assertThat(new String(stored)).doesNotContain("fake-ok-1234");
  }

  @Test
  @DisplayName("결제수단이 있으면 체험 종료일에 첫 결제 → 갱신일마다 다음 기간 결제, 같은 기간은 한 번만 청구")
  void trialToActiveAndRenewal() {
    assertThat(register("fake-ok-5678").status()).isEqualTo(200);
    Instant trialEnd = Instant.now().minus(Duration.ofHours(1));
    periodEndsAt(trialEnd);
    billing.runDue(Instant.now());
    assertThat(status()).isEqualTo("ACTIVE/ACTIVE");
    // 다음 기간: 체험 종료일부터 한 달
    Instant end =
        platformDb
            .jdbc()
            .sql(
                "select current_period_end from subscription where tenant_id = ? and status <> 'CANCELED'")
            .param(tenantId)
            .query(java.sql.Timestamp.class)
            .single()
            .toInstant();
    assertThat(end).isAfter(Instant.now().plus(Duration.ofDays(27)));

    billing.runDue(Instant.now());
    assertThat(invoiceCount()).as("같은 기간을 두 번 청구하지 않는다").isEqualTo(1);
  }

  @Test
  @DisplayName("결제 실패: 결제 확인 필요 → 1·3·7일 차 재시도 → 최종 실패 7일 뒤 정지 → 카드 바꾸면 복구")
  void failureRetriesThenSuspends() {
    assertThat(register("fake-fail-0000").status()).isEqualTo(200);
    // 20일 전이 갱신일이었던 것처럼: 재시도 일차(1·3·7일)가 모두 지나 있다
    periodEndsAt(Instant.now().minus(Duration.ofDays(20)));
    // 갱신일 결제 실패 + 같은 실행에서 (이미 지난) 1일 차 재시도
    billing.runDue(Instant.now());
    assertThat(status()).isEqualTo("PAST_DUE/PAST_DUE");
    assertThat(failures()).isEqualTo(2);
    var view = api.get(BILLING, owner);
    assertThat((String) view.json("$.outstanding.lastFailure")).contains("한도 초과");
    assertThat(addStudent().status()).as("결제 확인 필요 상태에서는 계속 쓸 수 있다").isEqualTo(201);

    billing.runDue(Instant.now()); // 3일 차
    assertThat(failures()).isEqualTo(3);
    assertThat(status()).isEqualTo("PAST_DUE/PAST_DUE");
    billing.runDue(Instant.now()); // 7일 차 = 마지막
    assertThat(failures()).isEqualTo(4);
    billing.runDue(Instant.now());
    assertThat(failures()).as("마지막 재시도 뒤에는 자동 결제하지 않는다").isEqualTo(4);
    assertThat(status()).isEqualTo("PAST_DUE/PAST_DUE");

    billing.runDue(Instant.now().plus(Duration.ofDays(6)));
    assertThat(status()).isEqualTo("PAST_DUE/PAST_DUE");
    billing.runDue(Instant.now().plus(Duration.ofDays(7)).plus(Duration.ofMinutes(5)));
    assertThat(status()).isEqualTo("SUSPENDED/SUSPENDED");

    var recovered = register("fake-ok-9999");
    assertThat(recovered.status()).as(recovered.body()).isEqualTo(200);
    assertThat(status()).isEqualTo("ACTIVE/ACTIVE");
    assertThat((Object) recovered.json("$.outstanding")).isNull();
  }

  @Test
  @DisplayName("해지 예약: 기간이 끝나면 해지되고 데이터 파기 예정일이 잡힌다. 예약은 취소할 수 있다")
  void cancelAtPeriodEnd() {
    assertThat(
            api.post("/api/v1/academy/subscription/cancel", owner, Map.of("cancel", true)).status())
        .isEqualTo(200);
    assertThat(
            (Boolean)
                api.post("/api/v1/academy/subscription/cancel", owner, Map.of("cancel", false))
                    .json("$.cancelAtPeriodEnd"))
        .isFalse();
    api.post("/api/v1/academy/subscription/cancel", owner, Map.of("cancel", true));
    periodEndsAt(Instant.now().minus(Duration.ofMinutes(1)));
    billing.runDue(Instant.now());
    assertThat(status()).isEqualTo("CANCELED/CANCELED");
    assertThat(
            platformDb
                .jdbc()
                .sql("select data_purge_at > now() + interval '29 days' from tenant where id = ?")
                .param(tenantId)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  private long invoiceCount() {
    return platformDb
        .jdbc()
        .sql("select count(*) from subscription_invoice where tenant_id = ?")
        .param(tenantId)
        .query(Long.class)
        .single();
  }

  private int failures() {
    return platformDb
        .jdbc()
        .sql("select count(*) from subscription_payment where tenant_id = ? and status = 'FAILED'")
        .param(tenantId)
        .query(Integer.class)
        .single();
  }
}
