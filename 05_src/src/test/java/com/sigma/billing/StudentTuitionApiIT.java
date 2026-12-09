package com.sigma.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학생 등록 시 수강료 등록과 학생별 수강료 API (FR-AC-060). 데모 학원(owner)으로 실제 HTTP 경로를 검증한다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudentTuitionApiIT extends IntegrationTestSupport {

  private static final String STUDENTS = "/api/v1/academy/students";
  private static final String THIS_MONTH = YearMonth.now(ZoneId.of("Asia/Seoul")).toString();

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
  @DisplayName("학생을 등록하면서 반 수강료(학생별 금액·할인)와 기타 항목을 함께 등록한다")
  void registerStudentWithTuitions() {
    UUID math = testData().classGroup(demo, "수강료-수학A-" + suffix(), 300_000);
    UUID eng = testData().classGroup(demo, "수강료-영어B-" + suffix(), 250_000);

    Response created =
        createStudent(
            "수강료학생" + suffix(),
            List.of(
                tuition(math, 280_000L, 30_000L, "성적 우수 장학"),
                tuition(eng, null, null, null),
                Map.of("name", "월 교재비", "amount", 15_000)));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat((List<String>) created.json("$.classNames")).hasSize(2);
    assertThat(((Number) created.json("$.monthlyTuition")).longValue())
        .isEqualTo(280_000 - 30_000 + 250_000 + 15_000);

    String studentId = created.json("$.id");
    Response list = api.get(STUDENTS + "/" + studentId + "/tuitions", owner);
    assertThat(list.status()).isEqualTo(200);
    assertThat((List<String>) list.json("$.items[*].name"))
        .containsExactlyInAnyOrder(name(math) + " 수강료", name(eng) + " 수강료", "월 교재비");
    assertThat((List<Integer>) list.json("$.items[?(@.classGroupId == '" + eng + "')].amount"))
        .containsExactly(250_000); // 금액을 비우면 반 기본 수강료
    assertThat((List<String>) list.json("$.items[*].startMonth")).containsOnly(THIS_MONTH);
    assertThat((List<String>) list.json("$.items[*].state")).containsOnly("ACTIVE");
    assertThat((List<Object>) list.json("$.enrolledClasses")).hasSize(2);

    Long enrollments =
        platformDb
            .jdbc()
            .sql(
                "select count(*) from student_tuition where student_id = ?::uuid and enrollment_id is not null")
            .param(studentId)
            .query(Long.class)
            .single();
    assertThat(enrollments).isEqualTo(2);
  }

  @Test
  @DisplayName("수강료 입력이 잘못되면 학생도 등록되지 않는다")
  void invalidTuitionRollsBackStudent() {
    UUID cg = testData().classGroup(demo, "롤백반-" + suffix(), 200_000);
    String name = "롤백학생" + suffix();

    Response tooMuch = createStudent(name, List.of(tuition(cg, 100_000L, 150_000L, "x")));
    assertThat(tooMuch.status()).isEqualTo(400);
    Response noReason = createStudent(name, List.of(tuition(cg, 100_000L, 10_000L, null)));
    assertThat(noReason.status()).isEqualTo(400);
    Response duplicate =
        createStudent(name, List.of(tuition(cg, null, null, null), tuition(cg, null, null, null)));
    assertThat(duplicate.status()).isEqualTo(400);
    Response noAmount = createStudent(name, List.of(Map.of("name", "특강")));
    assertThat(noAmount.status()).isEqualTo(400);

    assertThat((List<Object>) api.get(STUDENTS + "?q=" + name, owner).json("$")).isEmpty();
  }

  @Test
  @DisplayName("정원이 찬 반에는 등록할 수 없다")
  void fullClassIsRejected() {
    UUID cg = testData().classGroup(demo, "정원반-" + suffix(), 200_000);
    platformDb.jdbc().sql("update class_group set capacity = 1 where id = ?").param(cg).update();
    assertThat(createStudent("정원1" + suffix(), List.of(tuition(cg, null, null, null))).status())
        .isEqualTo(201);
    Response second = createStudent("정원2" + suffix(), List.of(tuition(cg, null, null, null)));
    assertThat(second.status()).isEqualTo(409);
    assertThat((String) second.json("$.detail")).contains("정원");
  }

  @Test
  @DisplayName("학생 수강료 추가·수정·청구 종료·삭제와 변경 이력")
  void manageStudentTuition() {
    UUID cg = testData().classGroup(demo, "관리반-" + suffix(), 300_000);
    String studentId = createStudent("관리학생" + suffix(), List.of()).json("$.id");
    String base = STUDENTS + "/" + studentId + "/tuitions";

    Response add = api.post(base, owner, tuition(cg, null, null, null));
    assertThat(add.status()).as(add.body()).isEqualTo(201);
    String id = add.json("$.id");

    // 같은 반 기간 겹침
    assertThat(api.post(base, owner, tuition(cg, 100_000L, null, null)).status()).isEqualTo(409);

    Map<String, Object> update = new HashMap<>();
    update.put("name", "수학 수강료(조정)");
    update.put("amount", 270_000);
    update.put("discount", 20_000);
    update.put("discountReason", "형제 재원");
    update.put("startMonth", THIS_MONTH);
    Response put = api.put(base + "/" + id, owner, update);
    assertThat(put.status()).as(put.body()).isEqualTo(200);

    Response end = api.post(base + "/" + id + "/end", owner, Map.of("endMonth", THIS_MONTH));
    assertThat(end.status()).as(end.body()).isEqualTo(200);
    Response list = api.get(base, owner);
    assertThat((Integer) list.json("$.items[0].amount")).isEqualTo(270_000);
    assertThat((String) list.json("$.items[0].endMonth")).isEqualTo(THIS_MONTH);

    // 청구서에 쓰인 항목은 삭제할 수 없다
    invoiceWith(UUID.fromString(studentId), UUID.fromString(id));
    assertThat(api.delete(base + "/" + id, owner).status()).isEqualTo(409);

    // 청구되지 않은 기타 항목은 삭제할 수 있다
    String extra = api.post(base, owner, Map.of("name", "주말 특강", "amount", 80_000)).json("$.id");
    assertThat(api.delete(base + "/" + extra, owner).status()).isEqualTo(204);

    List<String> actions = api.get(base + "/history", owner).json("$[*].action");
    assertThat(actions).containsExactly("DELETE", "CREATE", "END", "UPDATE", "CREATE");
  }

  @Test
  @DisplayName("반 기본 수강료를 바꾸면서 기본값을 쓰던 학생만 함께 바꾼다")
  void classDefaultChangeAppliesOnlyToDefaultStudents() {
    UUID cg = testData().classGroup(demo, "기본값반-" + suffix(), 300_000);
    String a = createStudent("기본A" + suffix(), List.of(tuition(cg, null, null, null))).json("$.id");
    String b =
        createStudent("기본B" + suffix(), List.of(tuition(cg, 250_000L, null, null))).json("$.id");

    Response r =
        api.put(
            "/api/v1/academy/class-groups/" + cg + "/tuition",
            owner,
            Map.of("amount", 320_000, "applyToStudents", true));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((Integer) r.json("$.changed")).isEqualTo(1);
    assertThat(
            (List<Integer>)
                api.get(STUDENTS + "/" + a + "/tuitions", owner).json("$.items[*].amount"))
        .containsExactly(320_000);
    assertThat(
            (List<Integer>)
                api.get(STUDENTS + "/" + b + "/tuitions", owner).json("$.items[*].amount"))
        .containsExactly(250_000);

    Response classes = api.get("/api/v1/academy/tuition/class-groups", owner);
    assertThat((List<Integer>) classes.json("$[?(@.id == '" + cg + "')].differs"))
        .containsExactly(1);
  }

  @Test
  @DisplayName("학생별 수강료 현황은 수강료가 없는 반을 알려 준다")
  void summaryFlagsMissingClassTuition() {
    UUID cg = testData().classGroup(demo, "누락반-" + suffix(), 300_000);
    String name = "누락학생" + suffix();
    String studentId = createStudent(name, List.of(tuition(cg, null, null, null))).json("$.id");
    String tuitionId =
        api.get(STUDENTS + "/" + studentId + "/tuitions", owner).json("$.items[0].id");
    assertThat(api.delete(STUDENTS + "/" + studentId + "/tuitions/" + tuitionId, owner).status())
        .isEqualTo(204);

    Response summary = api.get("/api/v1/academy/student-tuitions?q=" + name, owner);
    assertThat(summary.status()).isEqualTo(200);
    assertThat((Integer) summary.json("$[0].itemCount")).isZero();
    assertThat((List<String>) summary.json("$[0].missingClasses")).containsExactly(name(cg));
  }

  @Test
  @DisplayName("다른 학원 학생의 수강료는 조회·등록할 수 없다")
  void otherAcademyStudentIsNotFound() {
    Academy other = testData().academy("타학원-" + suffix());
    UUID student = testData().student(other, "1", "타학원학생");
    assertThat(api.get(STUDENTS + "/" + student + "/tuitions", owner).status()).isEqualTo(404);
    assertThat(
            api.post(
                    STUDENTS + "/" + student + "/tuitions",
                    owner,
                    Map.of("name", "교재비", "amount", 10_000))
                .status())
        .isEqualTo(404);
  }

  private Response createStudent(String name, List<Map<String, Object>> tuitions) {
    return api.post(
        STUDENTS,
        owner,
        Map.of(
            "name",
            name,
            "grade",
            "중2",
            "guardian",
            Map.of(
                "name",
                name + " 어머니",
                "phone",
                "010-0000-" + (1000 + (int) (Math.random() * 8999))),
            "tuitions",
            tuitions));
  }

  private static Map<String, Object> tuition(
      UUID classGroupId, Long amount, Long discount, String reason) {
    Map<String, Object> m = new HashMap<>();
    m.put("classGroupId", classGroupId.toString());
    m.put("amount", amount);
    m.put("discount", discount);
    m.put("discountReason", reason);
    return m;
  }

  private String name(UUID classGroupId) {
    return platformDb
        .jdbc()
        .sql("select name from class_group where id = ?")
        .param(classGroupId)
        .query(String.class)
        .single();
  }

  private void invoiceWith(UUID studentId, UUID tuitionId) {
    UUID invoiceId =
        platformDb
            .jdbc()
            .sql(
                """
                insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title,
                                     gross_amount, discount_amount, total_amount, due_date)
                values (?, ?, ?, ?, 'MANUAL', '수강료', 270000, 20000, 250000, ?) returning id
                """)
            .params(demo.tenantId(), demo.branchId(), studentId, "T-" + suffix(), LocalDate.now())
            .query(UUID.class)
            .single();
    platformDb
        .jdbc()
        .sql(
            """
            insert into invoice_item (tenant_id, invoice_id, student_tuition_id, description, unit_price, discount_amount, amount)
            values (?, ?, ?, '수강료', 270000, 20000, 250000)
            """)
        .params(demo.tenantId(), invoiceId, tuitionId)
        .update();
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
