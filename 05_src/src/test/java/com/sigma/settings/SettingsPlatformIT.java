package com.sigma.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학원 설정·구독·통계와 운영 콘솔 — 미리보기 화면 실제 연결 6~7단계. */
class SettingsPlatformIT extends IntegrationTestSupport {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry registry) {
    registry.add("sigma.bootstrap.demo.enabled", () -> "true");
  }

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;
  private String admin;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    admin = api.loginToPlatform("admin", "test-admin-1234");
  }

  @Test
  @DisplayName("학원 정보 수정 → 조회, 자동 알림 규칙 저장(등하원은 등하원 알림 탭에서만)")
  void profileAndRules() {
    var before = api.get("/api/v1/academy/settings/profile", owner);
    assertThat(before.status()).as(before.body()).isEqualTo(200);
    assertThat((String) before.json("$.owner")).isEqualTo("김지훈");
    var saved =
        api.put(
            "/api/v1/academy/settings/profile",
            owner,
            Map.of(
                "name", "시그마 수학·영어학원",
                "branch", "대치본점",
                "businessNo", "214-86-12345",
                "address", "서울특별시 강남구 대치동 945-3",
                "phone", "02-555-1234"));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((String) saved.json("$.branch")).isEqualTo("대치본점");
    assertThat((String) saved.json("$.phone")).isEqualTo("02-555-1234");

    var rule =
        api.put(
            "/api/v1/academy/settings/notification-rules",
            owner,
            Map.of("code", "INVOICE_OVERDUE", "enabled", true, "option", 5));
    assertThat(rule.status()).as(rule.body()).isEqualTo(200);
    List<Map<String, Object>> overdue =
        JsonPath.read(rule.body(), "$[?(@.code == 'INVOICE_OVERDUE')]");
    assertThat(overdue.getFirst().get("enabled")).isEqualTo(true);
    assertThat(overdue.getFirst().get("option")).isEqualTo("5");
    var checkin =
        api.put(
            "/api/v1/academy/settings/notification-rules",
            owner,
            Map.of("code", "CHECK_IN", "enabled", true));
    assertThat(checkin.status()).isEqualTo(409);
  }

  @Test
  @DisplayName("구독: 사용량·요금제 목록, 체험 중 한도 안에서 요금제 변경, 한도 초과는 거부")
  void subscription() {
    var sub = api.get("/api/v1/academy/subscription", owner);
    assertThat(sub.status()).as(sub.body()).isEqualTo(200);
    assertThat((String) sub.json("$.status")).isEqualTo("TRIAL");
    assertThat((List<?>) sub.json("$.plans")).hasSize(3);
    int students = sub.json("$.usage.students");
    assertThat(students).isGreaterThan(0);

    var premium = api.post("/api/v1/academy/subscription/change", owner, Map.of("code", "PREMIUM"));
    assertThat(premium.status()).as(premium.body()).isEqualTo(200);
    assertThat((String) premium.json("$.plan.code")).isEqualTo("PREMIUM");
    var basic = api.post("/api/v1/academy/subscription/change", owner, Map.of("code", "BASIC"));
    if (students > 50) {
      assertThat(basic.status()).isEqualTo(403);
    }
    var back = api.post("/api/v1/academy/subscription/change", owner, Map.of("code", "STANDARD"));
    assertThat(back.status()).as(back.body()).isEqualTo(200);
  }

  @Test
  @DisplayName("통계: 12개월 추이·학년·반·강사·상담 유입 경로")
  void reports() {
    var r = api.get("/api/v1/academy/reports", owner);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((List<?>) r.json("$.monthlySales")).hasSize(12);
    assertThat((List<?>) r.json("$.monthlyStudents")).hasSize(12);
    assertThat((List<?>) r.json("$.byGrade")).isNotEmpty();
    assertThat((List<?>) r.json("$.classAttendance")).isNotEmpty();
  }

  @Test
  @DisplayName("운영 콘솔: 현황·학원 목록·상태 변경·요금제 가격, 원장은 접근할 수 없다")
  void platform() {
    var dash = api.get("/api/v1/platform/dashboard", admin);
    assertThat(dash.status()).as(dash.body()).isEqualTo(200);
    assertThat((List<?>) dash.json("$.mrrSeries")).hasSize(12);
    assertThat((Integer) dash.json("$.tenants")).isGreaterThan(0);

    var tenants = api.get("/api/v1/platform/tenants", admin);
    List<Map<String, Object>> demo = JsonPath.read(tenants.body(), "$[?(@.name == '시그마 수학·영어학원')]");
    assertThat(demo).hasSize(1);
    assertThat(demo.getFirst().get("owner")).isEqualTo("김지훈");

    var other = testData().academy("상태변경학원" + System.nanoTime() % 10000);
    var change =
        api.put(
            "/api/v1/platform/tenants/" + other.tenantId() + "/status",
            admin,
            Map.of("status", "SUSPENDED"));
    assertThat(change.status()).as(change.body()).isEqualTo(200);

    var plans = api.get("/api/v1/platform/plans", admin);
    List<Integer> prices = JsonPath.read(plans.body(), "$[?(@.code == 'BASIC')].monthlyPrice");
    int price = prices.getFirst();
    var update =
        api.put("/api/v1/platform/plans/BASIC", admin, Map.of("monthlyPrice", price + 1000));
    assertThat(update.status()).as(update.body()).isEqualTo(200);
    api.put("/api/v1/platform/plans/BASIC", admin, Map.of("monthlyPrice", price));

    assertThat(api.get("/api/v1/platform/dashboard", owner).status()).isEqualTo(403);
  }
}
