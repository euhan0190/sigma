package com.sigma.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 할인 정책 API. 데모 학원은 다른 테스트(월 일괄 청구)와 함께 쓰므로 자동 할인은 꺼진 상태로 만들고 끝나면 지운다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class DiscountPolicyApiIT extends IntegrationTestSupport {

  private static final String POLICIES = "/api/v1/academy/discount-policies";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("임의 할인 정책 등록·수정·끄기·삭제")
  void crud() {
    String name = "테스트할인-" + suffix();
    Response created =
        api.post(
            POLICIES,
            owner,
            Map.of("name", name, "kind", "MANUAL", "type", "AMOUNT", "value", 30_000));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    try {
      assertThat((Boolean) created.json("$.active")).isTrue();
      assertThat((Integer) created.json("$.appliedCount")).isZero();

      Response updated =
          api.put(
              POLICIES + "/" + id,
              owner,
              Map.of("name", name, "kind", "MANUAL", "type", "RATE", "value", 10));
      assertThat(updated.status()).as(updated.body()).isEqualTo(200);
      assertThat((String) updated.json("$.type")).isEqualTo("RATE");

      Response off = api.put(POLICIES + "/" + id + "/active", owner, Map.of("active", false));
      assertThat((Boolean) off.json("$.active")).isFalse();

      assertThat((List<String>) api.get(POLICIES, owner).json("$[*].id")).contains(id);
    } finally {
      assertThat(api.delete(POLICIES + "/" + id, owner).status()).isEqualTo(204);
    }
    assertThat((List<String>) api.get(POLICIES, owner).json("$[*].id")).doesNotContain(id);
  }

  @Test
  @DisplayName("정률 100% 초과·0 이하·알 수 없는 종류는 400, 없는 정책은 404")
  void validation() {
    assertThat(
            api.post(
                    POLICIES,
                    owner,
                    Map.of("name", "x", "kind", "MANUAL", "type", "RATE", "value", 120))
                .status())
        .isEqualTo(400);
    assertThat(
            api.post(
                    POLICIES,
                    owner,
                    Map.of("name", "x", "kind", "MANUAL", "type", "AMOUNT", "value", 0))
                .status())
        .isEqualTo(400);
    assertThat(
            api.post(
                    POLICIES,
                    owner,
                    Map.of("name", "x", "kind", "OTHER", "type", "AMOUNT", "value", 1))
                .status())
        .isEqualTo(400);
    assertThat(
            api.put(POLICIES + "/" + UUID.randomUUID() + "/active", owner, Map.of("active", true))
                .status())
        .isEqualTo(404);
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
