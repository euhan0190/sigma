package com.sigma.student;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.LocalDate;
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

/** 학생 상세·수정·삭제 API (FR-AC-010~012). 데모 학원(owner)으로 실제 HTTP 경로를 검증한다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudentManageApiIT extends IntegrationTestSupport {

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
  @DisplayName("학생 정보와 기본 보호자를 수정한다 (연락처를 비워 보내면 그대로 둔다)")
  void updateStudent() {
    String id = create("수정전" + suffix(), phone());

    Map<String, Object> body = new HashMap<>();
    body.put("name", "수정후");
    body.put("grade", "중3");
    body.put("schoolName", "대명중");
    body.put("gender", "F");
    body.put("memo", "메모 수정");
    body.put("guardian", Map.of("name", "새 보호자", "relation", "FATHER", "phone", ""));
    Response put = api.put(STUDENTS + "/" + id, owner, body);
    assertThat(put.status()).as(put.body()).isEqualTo(200);
    assertThat((String) put.json("$.name")).isEqualTo("수정후");
    assertThat((String) put.json("$.grade")).isEqualTo("중3");
    assertThat((String) put.json("$.guardian.name")).isEqualTo("새 보호자");
    assertThat((String) put.json("$.guardian.relation")).isEqualTo("FATHER");
    assertThat((String) put.json("$.guardian.phone"))
        .doesNotContain("*")
        .matches("01[0-9]-[0-9]{3,4}-[0-9]{4}");

    // 보호자 연락처를 바꾸면 그 번호의 보호자로 다시 연결된다
    String newPhone = phone();
    body.put("guardian", Map.of("name", "다른 보호자", "phone", newPhone));
    Response relinked = api.put(STUDENTS + "/" + id, owner, body);
    assertThat(relinked.status()).as(relinked.body()).isEqualTo(200);
    assertThat((String) relinked.json("$.guardian.phone"))
        .endsWith(newPhone.substring(newPhone.length() - 4));
    Long links =
        platformDb
            .jdbc()
            .sql("select count(*) from student_guardian where student_id = ?::uuid")
            .param(id)
            .query(Long.class)
            .single();
    assertThat(links).isEqualTo(1);

    Response get = api.get(STUDENTS + "/" + id, owner);
    assertThat(get.status()).isEqualTo(200);
    assertThat((String) get.json("$.memo")).isEqualTo("메모 수정");
  }

  @Test
  @DisplayName("주소는 암호화해 저장하고, 사진은 2:3 · 가로 최대 500px JPEG로 맞춰 저장한다")
  void addressAndPhoto() throws Exception {
    String id = create("주소사진" + suffix(), phone());

    Map<String, Object> body = new HashMap<>();
    body.put("name", "주소사진");
    body.put("address", "서울시 서초구 반포동 9-9");
    body.put("guardian", Map.of("name", "보호자", "phone", ""));
    Response put = api.put(STUDENTS + "/" + id, owner, body);
    assertThat(put.status()).as(put.body()).isEqualTo(200);
    assertThat((String) put.json("$.address")).isEqualTo("서울시 서초구 반포동 9-9");
    assertThat((Boolean) put.json("$.hasPhoto")).isFalse();
    byte[] stored =
        platformDb
            .jdbc()
            .sql("select address_enc from student where id = ?::uuid")
            .param(id)
            .query(byte[].class)
            .single();
    assertThat(new String(stored, java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("반포동");

    // 1000x1000 PNG → 가운데 2:3으로 잘라 500x750 JPEG
    java.awt.image.BufferedImage img =
        new java.awt.image.BufferedImage(1000, 1000, java.awt.image.BufferedImage.TYPE_INT_RGB);
    java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(img, "png", png);
    String dataUrl =
        "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png.toByteArray());
    Response up = api.put(STUDENTS + "/" + id + "/photo", owner, Map.of("dataUrl", dataUrl));
    assertThat(up.status()).as(up.body()).isEqualTo(200);
    String saved = up.json("$.dataUrl");
    assertThat(saved).startsWith("data:image/jpeg;base64,");
    java.awt.image.BufferedImage out =
        javax.imageio.ImageIO.read(
            new java.io.ByteArrayInputStream(
                java.util.Base64.getDecoder().decode(saved.substring(saved.indexOf(',') + 1))));
    assertThat(out.getWidth()).isEqualTo(500);
    assertThat(out.getHeight()).isEqualTo(750);
    assertThat((Boolean) api.get(STUDENTS + "/" + id, owner).json("$.hasPhoto")).isTrue();
    assertThat((String) api.get(STUDENTS + "/" + id + "/photo", owner).json("$.dataUrl"))
        .isEqualTo(saved);

    assertThat(
            api.put(
                    STUDENTS + "/" + id + "/photo",
                    owner,
                    Map.of("dataUrl", "data:text/plain;base64,aGk="))
                .status())
        .isEqualTo(400);

    // 주소를 빈 문자열로 보내면 지운다, 사진 삭제
    body.put("address", "");
    assertThat((Object) api.put(STUDENTS + "/" + id, owner, body).json("$.address")).isNull();
    assertThat(api.delete(STUDENTS + "/" + id + "/photo", owner).status()).isEqualTo(204);
    assertThat((Object) api.get(STUDENTS + "/" + id + "/photo", owner).json("$.dataUrl")).isNull();
  }

  @Test
  @DisplayName("등록일자·등록상태를 지정해 등록한다. 재원이 아니면 수강 반·수강료를 넣을 수 없다")
  void enrolledOnAndStatus() {
    UUID cg = testData().classGroup(demo, "상태반-" + suffix(), 100_000);
    Response rejected =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                "휴원등록" + suffix(),
                "status",
                "PAUSED",
                "guardian",
                Map.of("name", "보호자", "phone", phone()),
                "tuitions",
                List.of(Map.of("classGroupId", cg.toString()))));
    assertThat(rejected.status()).isEqualTo(400);

    Response created =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                "휴원등록" + suffix(),
                "status",
                "PAUSED",
                "enrolledOn",
                "2026-03-02",
                "guardian",
                Map.of("name", "보호자", "phone", phone())));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    Response get = api.get(STUDENTS + "/" + id, owner);
    assertThat((String) get.json("$.status")).isEqualTo("PAUSED");
    assertThat((String) get.json("$.enrolledOn")).isEqualTo("2026-03-02");

    Map<String, Object> body = new HashMap<>();
    body.put("name", "휴원등록");
    body.put("enrolledOn", "2026-04-01");
    body.put("guardian", Map.of("name", "보호자", "phone", ""));
    Response put = api.put(STUDENTS + "/" + id, owner, body);
    assertThat(put.status()).as(put.body()).isEqualTo(200);
    assertThat((String) put.json("$.enrolledOn")).isEqualTo("2026-04-01");
    assertThat((String) put.json("$.status")).isEqualTo("PAUSED");
  }

  @Test
  @DisplayName("잘못 입력하면 400, 없는 학생은 404")
  void updateValidation() {
    String id = create("검증" + suffix(), phone());
    assertThat(api.put(STUDENTS + "/" + id, owner, Map.of("name", "")).status()).isEqualTo(400);
    assertThat(api.put(STUDENTS + "/" + id, owner, Map.of("name", "x", "phone", "02-123")).status())
        .isEqualTo(400);
    assertThat(api.put(STUDENTS + "/" + UUID.randomUUID(), owner, Map.of("name", "x")).status())
        .isEqualTo(404);
    assertThat(api.get(STUDENTS + "/" + UUID.randomUUID(), owner).status()).isEqualTo(404);
  }

  @Test
  @DisplayName("퇴원 처리한 학생은 수강료·반 배정·보호자와 함께 삭제된다")
  void deleteStudent() {
    UUID cg = testData().classGroup(demo, "삭제반-" + suffix(), 200_000);
    String guardianPhone = phone();
    Response created =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                "삭제학생" + suffix(),
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone),
                "tuitions",
                List.of(Map.of("classGroupId", cg.toString()))));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String id = created.json("$.id");
    withdraw(id);

    assertThat(api.delete(STUDENTS + "/" + id, owner).status()).isEqualTo(204);
    assertThat(api.get(STUDENTS + "/" + id, owner).status()).isEqualTo(404);
    assertThat(count("select count(*) from enrollment where student_id = ?::uuid", id)).isZero();
    assertThat(count("select count(*) from student_tuition where student_id = ?::uuid", id))
        .isZero();
    assertThat(
            count(
                "select count(*) from audit_log where action = 'STUDENT_DELETE' and target_id = ?::uuid",
                id))
        .isEqualTo(1);
    // 다른 학생과 연결되지 않은 보호자는 함께 지워지므로 같은 번호로 다시 등록할 수 있다
    assertThat(create("재등록" + suffix(), guardianPhone)).isNotBlank();
  }

  @Test
  @DisplayName("재원 학생은 삭제할 수 없고(409), 퇴원 후 삭제하면 결제 없는 청구서는 지워지고 수납 기록은 학생 연결만 끊겨 남는다")
  void onlyWithdrawnStudentCanBeDeleted() {
    String id = create("청구학생" + suffix(), phone());
    String unpaidNo = "D-" + suffix();
    platformDb
        .jdbc()
        .sql(
            """
            insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title,
                                 gross_amount, discount_amount, total_amount, due_date)
            values (?, ?, ?::uuid, ?, 'MANUAL', '수강료', 100000, 0, 100000, ?)
            """)
        .params(demo.tenantId(), demo.branchId(), id, unpaidNo, LocalDate.now())
        .update();
    Response r = api.delete(STUDENTS + "/" + id, owner);
    assertThat(r.status()).isEqualTo(409);
    assertThat((String) r.json("$.detail")).contains("퇴원 처리된 학생만");
    assertThat(api.get(STUDENTS + "/" + id, owner).status()).isEqualTo(200);

    // 결제가 있는 청구서 (수납 기록)
    String paidNo = "P-" + suffix();
    UUID paidInvoice =
        platformDb
            .jdbc()
            .sql(
                """
                insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title,
                                     gross_amount, discount_amount, total_amount, paid_amount, status, due_date)
                values (?, ?, ?::uuid, ?, 'MANUAL', '수강료', 50000, 0, 50000, 50000, 'PAID', ?) returning id
                """)
            .params(demo.tenantId(), demo.branchId(), id, paidNo, LocalDate.now())
            .query(UUID.class)
            .single();
    platformDb
        .jdbc()
        .sql(
            """
            insert into tuition_payment (tenant_id, invoice_id, method, channel, amount, status, payer_name, paid_at)
            values (?, ?, 'CASH', 'OFFLINE', 50000, 'PAID', '홍길동 어머니', now())
            """)
        .params(demo.tenantId(), paidInvoice)
        .update();

    withdraw(id);
    Response deleted = api.delete(STUDENTS + "/" + id, owner);
    assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);
    assertThat(count("select count(*) from invoice where student_id = ?::uuid", id)).isZero();
    // 결제 없는 청구서는 지워지고, 수납 기록은 남되 학생 연결·납부자 이름이 지워진다
    assertThat(count("select count(*) from invoice where invoice_no = ?", unpaidNo)).isZero();
    assertThat(
            count(
                "select count(*) from invoice where invoice_no = ? and student_id is null", paidNo))
        .isEqualTo(1);
    assertThat(
            count(
                """
                select count(*) from tuition_payment p join invoice i on i.id = p.invoice_id
                 where i.invoice_no = ? and p.amount = 50000 and p.payer_name is null
                """,
                paidNo))
        .isEqualTo(1);
    // 수납 내역 화면에도 그대로 나온다
    Response payments = api.get("/api/v1/academy/payments", owner);
    assertThat(payments.status()).isEqualTo(200);
    assertThat(payments.body()).contains(paidNo).contains("(삭제된 학생)");
  }

  private void withdraw(String id) {
    Response r =
        api.post(
            STUDENTS + "/" + id + "/status-changes",
            owner,
            Map.of("toStatus", "WITHDRAWN", "effectiveOn", LocalDate.now().toString()));
    assertThat(r.status()).as(r.body()).isLessThan(300);
  }

  @Test
  @DisplayName("다른 학원 학생은 조회·수정·삭제할 수 없다")
  void otherAcademyStudentIsNotFound() {
    Academy other = testData().academy("타학원-" + suffix());
    UUID student = testData().student(other, "1", "타학원학생");
    assertThat(api.get(STUDENTS + "/" + student, owner).status()).isEqualTo(404);
    assertThat(api.put(STUDENTS + "/" + student, owner, Map.of("name", "x")).status())
        .isEqualTo(404);
    assertThat(api.delete(STUDENTS + "/" + student, owner).status()).isEqualTo(404);
  }

  private String create(String name, String guardianPhone) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "grade",
                "중2",
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  private long count(String sql, String id) {
    return platformDb.jdbc().sql(sql).param(id).query(Long.class).single();
  }

  private static String phone() {
    return "010-0000-" + (1000 + (int) (Math.random() * 8999));
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
