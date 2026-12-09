package com.sigma.billing.expense;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 회계 관리(지출·증빙·고정자산·합계표) API. 데모 학원을 함께 쓰므로 다른 데이터가 없는 먼 연도(2031)에 만들고 지운다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ExpenseApiIT extends IntegrationTestSupport {

  private static final String EXPENSES = "/api/v1/academy/expenses";
  private static final int YEAR = 2031;

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  private Map<String, Object> expense(String account, long amount, String pay, String proof) {
    Map<String, Object> m = new HashMap<>();
    m.put("spentOn", YEAR + "-03-10");
    m.put("amount", amount);
    m.put("merchant", "테스트상점-" + suffix());
    m.put("account", account);
    m.put("payMethod", pay);
    m.put("proofType", proof);
    m.put("businessRatio", 100);
    return m;
  }

  @Test
  @DisplayName("지출 등록 시 증빙 기준 확인 사항이 붙고, 합계표·마감·파일 첨부가 동작한다")
  void flagsSummaryAndClose() {
    String a =
        api.post(EXPENSES, owner, expense("SUPPLIES", 45_000, "CASH", "SIMPLE_RECEIPT"))
            .json("$.id");
    String b =
        api.post(EXPENSES, owner, expense("ENTERTAINMENT", 50_000, "CASH", "SIMPLE_RECEIPT"))
            .json("$.id");
    Map<String, Object> gift = expense("EVENT_GIFT", 250_000, "TRANSFER", "EVENT_NOTICE");
    gift.put("counterparty", "원생 학부모 결혼");
    String c = api.post(EXPENSES, owner, gift).json("$.id");
    Map<String, Object> spouse = expense("EQUIPMENT", 1_200_000, "SPOUSE_CARD", "CARD");
    spouse.put("businessRatio", 50);
    Response d = api.post(EXPENSES, owner, spouse);
    assertThat(d.status()).as(d.body()).isEqualTo(201);
    String dId = d.json("$.id");
    try {
      List<Map<String, Object>> list =
          api.get(EXPENSES + "?from=" + YEAR + "-01-01&to=" + YEAR + "-12-31", owner).json("$");
      Map<String, List<String>> flags = new HashMap<>();
      Map<String, Integer> deductible = new HashMap<>();
      for (Map<String, Object> e : list) {
        flags.put((String) e.get("id"), (List<String>) e.get("flags"));
        deductible.put((String) e.get("id"), ((Number) e.get("deductible")).intValue());
      }
      assertThat(flags.get(a)).contains("PENALTY", "NO_FILE");
      assertThat(deductible.get(a)).isEqualTo(45_000);
      assertThat(flags.get(b)).contains("NOT_DEDUCTIBLE");
      assertThat(deductible.get(b)).isZero();
      assertThat(flags.get(c)).contains("NOT_DEDUCTIBLE").doesNotContain("EVENT_NO_NOTICE");
      assertThat(flags.get(dId)).contains("ASSET", "SPOUSE", "RATIO", "NO_FILE");
      assertThat(deductible.get(dId)).isEqualTo(600_000);

      // 증빙 파일을 붙이면 NO_FILE이 빠진다
      MockMultipartFile photo =
          new MockMultipartFile(
              "files", "영수증.jpg", "image/jpeg", "jpg".getBytes(StandardCharsets.UTF_8));
      Response up = api.multipart(EXPENSES + "/" + a + "/files", owner, Map.of(), List.of(photo));
      assertThat(up.status()).as(up.body()).isEqualTo(200);
      assertThat((List<String>) up.json("$.flags")).doesNotContain("NO_FILE");
      String fileId = up.json("$.files[0].id");
      assertThat(api.get("/api/v1/academy/expense-files/" + fileId, owner).status()).isEqualTo(200);
      MockMultipartFile exe =
          new MockMultipartFile("files", "a.exe", "application/octet-stream", new byte[] {1});
      assertThat(
              api.multipart(EXPENSES + "/" + a + "/files", owner, Map.of(), List.of(exe)).status())
          .isEqualTo(400);

      // 배우자 공제 제외 표시
      assertThat(
              api.put(
                      EXPENSES + "/spouse-excluded",
                      owner,
                      Map.of("ids", List.of(dId), "excluded", true))
                  .status())
          .isEqualTo(200);

      Response sum = api.get("/api/v1/academy/accounting/summary?year=" + YEAR, owner);
      assertThat(sum.status()).as(sum.body()).isEqualTo(200);
      assertThat(((Number) sum.json("$.expenseAmount")).longValue()).isEqualTo(1_545_000);
      assertThat(((Number) sum.json("$.expenseDeductible")).longValue()).isEqualTo(645_000);
      assertThat(((Number) sum.json("$.entertainment.limit")).longValue())
          .isGreaterThanOrEqualTo(36_000_000);

      // 마감하면 고칠 수 없다
      api.put(
          "/api/v1/academy/accounting/settings/closed-years",
          owner,
          Map.of("year", YEAR, "closed", true));
      assertThat(api.delete(EXPENSES + "/" + a, owner).status()).isEqualTo(409);
      api.put(
          "/api/v1/academy/accounting/settings/closed-years",
          owner,
          Map.of("year", YEAR, "closed", false));
    } finally {
      for (String id : List.of(a, b, c, dId)) {
        api.delete(EXPENSES + "/" + id, owner);
      }
    }
  }

  @Test
  @DisplayName("카드 내역 가져오기: 같은 가져오기 키는 한 번만 들어가고 가맹점 분류를 기억한다")
  void importDedupAndLearn() {
    String merchant = "테스트문구 (강남점)-" + suffix();
    Map<String, Object> row = new HashMap<>();
    row.put("spentOn", YEAR + "-04-02");
    row.put("amount", 12_000);
    row.put("merchant", merchant);
    row.put("account", "SUPPLIES");
    row.put("payMethod", "OWN_CARD");
    row.put("proofType", "CARD");
    row.put("importKey", "IT|" + merchant);
    Response first =
        api.post(EXPENSES + "/import", owner, Map.of("rows", List.of(row), "learn", true));
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    assertThat((Integer) first.json("$.created")).isEqualTo(1);
    Response again =
        api.post(EXPENSES + "/import", owner, Map.of("rows", List.of(row), "learn", true));
    assertThat((Integer) again.json("$.skipped")).isEqualTo(1);
    List<String> keys = api.get("/api/v1/academy/expense-rules", owner).json("$[*].merchantKey");
    assertThat(keys).contains(ExpenseController.merchantKey(merchant));

    List<Map<String, Object>> list =
        api.get(EXPENSES + "?from=" + YEAR + "-04-01&to=" + YEAR + "-04-30", owner).json("$");
    for (Map<String, Object> e : list) {
      if (merchant.equals(e.get("merchant"))) {
        api.delete(EXPENSES + "/" + e.get("id"), owner);
      }
    }
  }

  @Test
  @DisplayName("고정자산: 정액법 월할, 폐기한 해에 남은 금액을 처분손실로")
  void fixedAsset() {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "냉난방기-" + suffix());
    body.put("category", "EQUIPMENT");
    body.put("acquiredOn", YEAR + "-12-05");
    body.put("cost", 1_390_000);
    body.put("usefulYears", 5);
    body.put("proofType", "TAX_INVOICE");
    Response created = api.post("/api/v1/academy/fixed-assets", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    try {
      List<Map<String, Object>> list =
          api.get("/api/v1/academy/fixed-assets?year=" + YEAR, owner).json("$");
      Map<String, Object> asset =
          list.stream().filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow();
      Map<String, Object> thisYear = (Map<String, Object>) asset.get("thisYear");
      assertThat(((Number) thisYear.get("depreciation")).longValue()).isEqualTo(23_166);
      assertThat((List<?>) asset.get("schedule")).hasSize(6);

      body.put("disposedOn", (YEAR + 1) + "-06-30");
      Response upd = api.put("/api/v1/academy/fixed-assets/" + id, owner, body);
      assertThat(upd.status()).as(upd.body()).isEqualTo(200);
      List<Map<String, Object>> next =
          api.get("/api/v1/academy/fixed-assets?year=" + (YEAR + 1), owner).json("$");
      Map<String, Object> y2 =
          (Map<String, Object>)
              next.stream()
                  .filter(x -> id.equals(x.get("id")))
                  .findFirst()
                  .orElseThrow()
                  .get("thisYear");
      long dep = ((Number) y2.get("depreciation")).longValue();
      long loss = ((Number) y2.get("disposalLoss")).longValue();
      assertThat(dep + loss + 23_166).isEqualTo(1_390_000);
      assertThat(((Number) y2.get("bookValue")).longValue()).isZero();
    } finally {
      assertThat(api.delete("/api/v1/academy/fixed-assets/" + id, owner).status()).isEqualTo(204);
    }
  }

  private static String suffix() {
    return java.util.UUID.randomUUID().toString().substring(0, 8);
  }
}
