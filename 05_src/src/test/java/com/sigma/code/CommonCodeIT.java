package com.sigma.code;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학원 설정 > 공통코드: 기본 코드 이관, 그룹·코드 관리, 시스템 그룹 보호. 데모 학원(owner)으로 검증한다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class CommonCodeIT extends IntegrationTestSupport {

  private static final String GROUPS = "/api/v1/academy/settings/code-groups";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("새 학원에는 화면에서 쓰던 기본 공통코드(학년·상태·결제 수단 등)가 들어 있다")
  void defaultCodesAreSeeded() {
    Response lookup = api.get("/api/v1/academy/codes", owner);
    assertThat(lookup.status()).as(lookup.body()).isEqualTo(200);
    assertThat((List<String>) lookup.json("$[*].groupCode"))
        .contains(
            "GRADE",
            "STUDENT_STATUS",
            "ATTENDANCE_STATUS",
            "INVOICE_STATUS",
            "PAYMENT_METHOD",
            "LEAD_STATUS",
            "LEAD_SOURCE",
            "GUARDIAN_RELATION");
    assertThat((List<String>) lookup.json("$[?(@.groupCode == 'GRADE')].codes[*].code"))
        .startsWith("초1")
        .contains("중1", "고3");
    assertThat((List<String>) lookup.json("$[?(@.groupCode == 'STUDENT_STATUS')].codes[*].attr1"))
        .containsExactly("good", "warning", "neutral");
  }

  @Test
  @DisplayName("일반 그룹은 만들고, 코드를 추가·수정·삭제·사용 중지할 수 있다")
  void manageCustomGroup() {
    String groupCode = "TEST_" + Long.toString(System.nanoTime(), 36).toUpperCase();
    Response created = api.post(GROUPS, owner, Map.of("groupCode", groupCode, "name", "테스트 그룹"));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat((Boolean) created.json("$.system")).isFalse();
    assertThat(api.post(GROUPS, owner, Map.of("groupCode", groupCode, "name", "중복")).status())
        .isEqualTo(409);

    String codes = GROUPS + "/" + groupCode + "/codes";
    Response saved =
        api.put(
            codes,
            owner,
            Map.of("codes", List.of(code("A", "에이", 1, true), code("B", "비", 2, false))));
    assertThat(saved.status()).as(saved.body()).isEqualTo(200);
    assertThat((List<String>) saved.json("$[*].code")).containsExactly("A", "B");

    // 사용 중지한 코드는 화면용 조회에 나오지 않는다
    Response lookup = api.get("/api/v1/academy/codes", owner);
    assertThat((List<String>) lookup.json("$[?(@.groupCode == '" + groupCode + "')].codes[*].code"))
        .containsExactly("A");

    // 목록에서 빠진 코드는 삭제된다
    Response replaced =
        api.put(
            codes,
            owner,
            Map.of("codes", List.of(code("C", "씨", 1, true), code("A", "에이2", 2, true))));
    assertThat((List<String>) replaced.json("$[*].code")).containsExactly("C", "A");
    assertThat((List<String>) replaced.json("$[*].name")).containsExactly("씨", "에이2");

    assertThat(
            api.put(
                    codes,
                    owner,
                    Map.of("codes", List.of(code("X", "1", 1, true), code("X", "2", 2, true))))
                .status())
        .isEqualTo(400);

    assertThat(api.delete(GROUPS + "/" + groupCode, owner).status()).isEqualTo(204);
    assertThat(api.get(codes, owner).status()).isEqualTo(404);
  }

  @Test
  @DisplayName("시스템 그룹은 이름·순서·속성만 고칠 수 있고 코드 추가·삭제·사용 중지·그룹 삭제는 막는다")
  void systemGroupIsProtected() {
    String codes = GROUPS + "/STUDENT_STATUS/codes";
    List<Map<String, Object>> current = api.get(codes, owner).json("$");
    assertThat(current).hasSize(3);

    List<Map<String, Object>> added = new ArrayList<>(current);
    added.add(code("GRADUATED", "졸업", 9, true));
    assertThat(api.put(codes, owner, Map.of("codes", added)).status()).isEqualTo(409);
    assertThat(api.put(codes, owner, Map.of("codes", current.subList(0, 2))).status())
        .isEqualTo(409);

    List<Map<String, Object>> disabled = copy(current);
    disabled.get(0).put("enabled", false);
    assertThat(api.put(codes, owner, Map.of("codes", disabled)).status()).isEqualTo(409);

    List<Map<String, Object>> renamed = copy(current);
    renamed.get(0).put("name", "재원중");
    Response ok = api.put(codes, owner, Map.of("codes", renamed));
    assertThat(ok.status()).as(ok.body()).isEqualTo(200);
    assertThat((List<String>) ok.json("$[*].name")).contains("재원중");
    assertThat(api.put(codes, owner, Map.of("codes", current)).status()).isEqualTo(200); // 원복

    assertThat(api.delete(GROUPS + "/STUDENT_STATUS", owner).status()).isEqualTo(409);
  }

  private static Map<String, Object> code(
      String code, String name, int sortOrder, boolean enabled) {
    Map<String, Object> m = new HashMap<>();
    m.put("code", code);
    m.put("name", name);
    m.put("sortOrder", sortOrder);
    m.put("enabled", enabled);
    return m;
  }

  private static List<Map<String, Object>> copy(List<Map<String, Object>> rows) {
    return rows.stream().map(r -> (Map<String, Object>) new HashMap<>(r)).toList();
  }
}
