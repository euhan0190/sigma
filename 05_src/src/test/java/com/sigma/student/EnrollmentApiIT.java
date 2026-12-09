package com.sigma.student;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 등록한 학생의 반 배정·해제와 반 화면의 수강생 추가 (FR-AC-032) */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class EnrollmentApiIT extends IntegrationTestSupport {

  private static final String STUDENTS = "/api/v1/academy/students";

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;
  private Academy demo;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
    demo =
        platformDb
            .jdbc()
            .sql(
                """
                select m.tenant_id, b.id from tenant_member m
                  join user_account u on u.id = m.user_id
                  join branch b on b.tenant_id = m.tenant_id and b.is_default
                 where u.login_id = 'owner'
                """)
            .query((rs, i) -> new Academy(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
            .single();
  }

  @Test
  @DisplayName("반 없이 등록한 학생을 나중에 반에 배정하고, 반 미지정 수강료를 그 반에 연결한다")
  void enrollLaterAndLinkTuition() {
    UUID cg = testData().classGroup(demo, "배정반-" + suffix(), 300_000);
    String studentId =
        createStudent("배정학생" + suffix(), List.of(Map.of("name", "월 수강료", "amount", 300_000)));
    String tuitionId =
        api.get(STUDENTS + "/" + studentId + "/tuitions", owner).json("$.items[0].id");

    Response enroll =
        api.post(
            STUDENTS + "/" + studentId + "/enrollments",
            owner,
            Map.of("classGroupId", cg.toString(), "tuition", "LINK", "tuitionId", tuitionId));
    assertThat(enroll.status()).as(enroll.body()).isEqualTo(201);

    Response list = api.get(STUDENTS + "/" + studentId + "/enrollments", owner);
    assertThat((List<String>) list.json("$[*].classGroupId")).containsExactly(cg.toString());
    Response tuitions = api.get(STUDENTS + "/" + studentId + "/tuitions", owner);
    assertThat((List<Object>) tuitions.json("$.items")).hasSize(1); // 이중 청구 없음
    assertThat((String) tuitions.json("$.items[0].classGroupId")).isEqualTo(cg.toString());
    assertThat((List<String>) api.get(STUDENTS + "/" + studentId, owner).json("$.classNames"))
        .hasSize(1);

    // 같은 반 다시 배정은 거부
    Response again =
        api.post(
            STUDENTS + "/" + studentId + "/enrollments",
            owner,
            Map.of("classGroupId", cg.toString(), "tuition", "NONE"));
    assertThat(again.status()).isEqualTo(409);

    // 해제: 수강료는 이번 달까지
    String enrollmentId = list.json("$[0].id");
    Response end =
        api.post(
            STUDENTS + "/" + studentId + "/enrollments/" + enrollmentId + "/end",
            owner,
            Map.of("endTuition", true));
    assertThat(end.status()).as(end.body()).isEqualTo(204);
    assertThat((List<Object>) api.get(STUDENTS + "/" + studentId + "/enrollments", owner).json("$"))
        .isEmpty();
    assertThat(
            (String)
                api.get(STUDENTS + "/" + studentId + "/tuitions", owner)
                    .json("$.items[0].endMonth"))
        .isNotNull();

    // 같은 날 다시 배정해도 된다 (NEW: 기존 수강료가 이번 달까지 남아 있으면 연결만)
    Response reenroll =
        api.post(
            STUDENTS + "/" + studentId + "/enrollments",
            owner,
            Map.of("classGroupId", cg.toString(), "tuition", "NEW"));
    assertThat(reenroll.status()).as(reenroll.body()).isEqualTo(201);
    Response after = api.get(STUDENTS + "/" + studentId + "/tuitions", owner);
    assertThat((List<Object>) after.json("$.items")).hasSize(1);
    assertThat((Object) after.json("$.items[0].endMonth")).isNull();
  }

  @Test
  @DisplayName("반 화면에서 수강생 여러 명을 배정하면 반 기본 수강료가 만들어지고, 이미 수강 중인 학생은 건너뛴다")
  void addStudentsToClass() {
    UUID cg = testData().classGroup(demo, "일괄반-" + suffix(), 250_000);
    String a = createStudent("일괄A" + suffix(), List.of());
    String b = createStudent("일괄B" + suffix(), List.of());

    Response first =
        api.post(
            "/api/v1/academy/class-groups/" + cg + "/students",
            owner,
            Map.of("studentIds", List.of(a, b), "withTuition", true));
    assertThat(first.status()).as(first.body()).isEqualTo(200);
    assertThat((Integer) first.json("$.enrolled")).isEqualTo(2);
    assertThat(
            (List<Integer>)
                api.get(STUDENTS + "/" + a + "/tuitions", owner).json("$.items[*].amount"))
        .containsExactly(250_000);

    Response second =
        api.post(
            "/api/v1/academy/class-groups/" + cg + "/students",
            owner,
            Map.of("studentIds", List.of(a)));
    assertThat((Integer) second.json("$.enrolled")).isZero();
    assertThat((List<String>) second.json("$.skipped")).hasSize(1);

    Response roster = api.get("/api/v1/academy/class-groups/" + cg + "/roster", owner);
    assertThat((List<Object>) roster.json("$")).hasSize(2);
  }

  @Test
  @DisplayName("한 학생이 여러 반을 듣고, 반마다 월 수강료는 반 기본값을 따르다가 수기로 정한 금액이 최종이 된다")
  void perClassAmountPerStudent() {
    UUID mwf = testData().classGroup(demo, "월수금-" + suffix(), 300_000);
    UUID tts = testData().classGroup(demo, "화목토-" + suffix(), 200_000);
    String studentId = createStudent("다반학생" + suffix(), List.of());
    String base = STUDENTS + "/" + studentId + "/enrollments";

    assertThat(
            api.post(base, owner, Map.of("classGroupId", mwf.toString(), "tuition", "NEW"))
                .status())
        .isEqualTo(201);
    assertThat(
            api.post(
                    base,
                    owner,
                    Map.of("classGroupId", tts.toString(), "tuition", "NEW", "amount", 180_000))
                .status())
        .isEqualTo(201);

    Response list = api.get(base, owner);
    assertThat((List<Object>) list.json("$")).hasSize(2);
    assertThat((List<Integer>) list.json("$[?(@.classGroupId == '" + mwf + "')].tuitionAmount"))
        .containsExactly(300_000);
    assertThat((List<Integer>) list.json("$[?(@.classGroupId == '" + tts + "')].tuitionAmount"))
        .containsExactly(180_000);

    // 월수금 반을 수기로 280,000원으로 조정 → 최종 금액
    String mwfEnrollment =
        ((List<String>) list.json("$[?(@.classGroupId == '" + mwf + "')].id")).getFirst();
    Response set =
        api.put(base + "/" + mwfEnrollment + "/tuition", owner, Map.of("amount", 280_000));
    assertThat(set.status()).as(set.body()).isEqualTo(204);
    assertThat(
            ((Number) api.get(STUDENTS + "/" + studentId, owner).json("$.monthlyTuition"))
                .longValue())
        .isEqualTo(280_000 + 180_000);

    // 반 기본 수강료가 바뀌어도 수기로 정한 금액은 그대로
    api.put(
        "/api/v1/academy/class-groups/" + mwf + "/tuition",
        owner,
        Map.of("amount", 320_000, "applyToStudents", true));
    assertThat(
            (List<Integer>)
                api.get(base, owner).json("$[?(@.classGroupId == '" + mwf + "')].tuitionAmount"))
        .containsExactly(280_000);

    // 기본값으로 되돌리면 반 기본 수강료
    java.util.Map<String, Object> reset = new java.util.HashMap<>();
    reset.put("amount", null);
    assertThat(api.put(base + "/" + mwfEnrollment + "/tuition", owner, reset).status())
        .isEqualTo(204);
    assertThat(
            (List<Integer>)
                api.get(base, owner).json("$[?(@.classGroupId == '" + mwf + "')].tuitionAmount"))
        .containsExactly(320_000);

    // 반 화면 수강생 목록에도 학생별 금액이 보인다
    Response roster = api.get("/api/v1/academy/class-groups/" + tts + "/roster", owner);
    assertThat((List<Integer>) roster.json("$[*].tuitionAmount")).containsExactly(180_000);
    assertThat((List<Integer>) roster.json("$[*].defaultAmount")).containsExactly(200_000);
  }

  private String createStudent(String name, List<Map<String, Object>> tuitions) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중1",
                "guardian",
                Map.of(
                    "name",
                    name + " 어머니",
                    "phone",
                    "010-0000-" + (1000 + (int) (Math.random() * 8999))),
                "tuitions",
                tuitions));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
