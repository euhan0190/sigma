package com.sigma.student;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 학생 상세·개인정보 원문·휴원·복원·퇴원 API (FR-AC-013, 014). */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudentStatusApiIT extends IntegrationTestSupport {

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
  @DisplayName("학생 상세는 수강 반(학생 수강료)·보호자(연락처 그대로)·형제를 준다")
  void detail() {
    UUID cg = testData().classGroup(demo, "상세반-" + suffix(), 300_000);
    String phone = phone();
    String older =
        create(
            "형" + suffix(),
            phone,
            List.of(Map.of("classGroupId", cg.toString(), "amount", 280_000)));
    String younger = create("동생" + suffix(), phone, List.of());

    Response r = api.get(STUDENTS + "/" + older + "/detail", owner);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((Integer) r.json("$.classes[0].studentTuition")).isEqualTo(280_000);
    assertThat((Integer) r.json("$.classes[0].tuition")).isEqualTo(300_000);
    assertThat((String) r.json("$.student.guardians[0].phone"))
        .doesNotContain("*")
        .matches("01[0-9]-[0-9]{3,4}-[0-9]{4}");
    assertThat((List<String>) r.json("$.siblings[*].id")).containsExactly(younger);
    assertThat(api.get(STUDENTS + "/" + UUID.randomUUID() + "/detail", owner).status())
        .isEqualTo(404);
  }

  @Test
  @DisplayName("개인정보 원문 조회는 원래 번호를 주고 감사 로그를 남긴다")
  void pii() {
    String phone = phone();
    String id = create("원문" + suffix(), phone, List.of());
    Response r = api.get(STUDENTS + "/" + id + "/pii", owner);
    assertThat(r.status()).isEqualTo(200);
    assertThat((String) r.json("$.guardians[0].phone")).isEqualTo(phone);
    long logs =
        platformDb
            .jdbc()
            .sql(
                "select count(*) from audit_log where action = 'STUDENT_PII_READ' and target_id = ?::uuid")
            .param(id)
            .query(Long.class)
            .single();
    assertThat(logs).isEqualTo(1);
  }

  @Test
  @DisplayName("휴원하면 반 배정과 수강료가 그 달까지로 끝나고, 복원하면 재원으로 돌아온다")
  void pauseAndRestore() {
    UUID cg = testData().classGroup(demo, "휴원반-" + suffix(), 300_000);
    String id = create("휴원" + suffix(), phone(), List.of(Map.of("classGroupId", cg.toString())));
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    Response pause =
        api.post(
            STUDENTS + "/" + id + "/status-changes",
            owner,
            Map.of("toStatus", "PAUSED", "effectiveOn", today.toString(), "reason", "해외 체류"));
    assertThat(pause.status()).as(pause.body()).isEqualTo(200);
    assertThat((Integer) pause.json("$.endedEnrollments")).isEqualTo(1);
    assertThat((Integer) pause.json("$.endedTuitions")).isEqualTo(1);

    Response tuition = api.get(STUDENTS + "/" + id + "/tuitions", owner);
    assertThat((String) tuition.json("$.items[0].endMonth"))
        .isEqualTo(YearMonth.from(today).toString());
    assertThat((List<Object>) tuition.json("$.enrolledClasses")).isEmpty();

    Response detail = api.get(STUDENTS + "/" + id + "/detail", owner);
    assertThat((String) detail.json("$.student.status")).isEqualTo("PAUSED");
    assertThat((String) detail.json("$.student.statusReason")).isEqualTo("해외 체류");

    // 같은 상태로는 바꿀 수 없다
    assertThat(
            api.post(
                    STUDENTS + "/" + id + "/status-changes",
                    owner,
                    Map.of("toStatus", "PAUSED", "effectiveOn", today.toString()))
                .status())
        .isEqualTo(409);

    Response restore =
        api.post(
            STUDENTS + "/" + id + "/status-changes",
            owner,
            Map.of("toStatus", "ENROLLED", "effectiveOn", today.toString()));
    assertThat(restore.status()).as(restore.body()).isEqualTo(200);
    assertThat((List<String>) restore.json("$.history[*].toStatus"))
        .containsExactly("ENROLLED", "PAUSED");
    assertThat((String) api.get(STUDENTS + "/" + id + "/detail", owner).json("$.student.status"))
        .isEqualTo("ENROLLED");
  }

  @Test
  @DisplayName("퇴원하면 퇴원일·사유가 남는다")
  void withdraw() {
    String id = create("퇴원" + suffix(), phone(), List.of());
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    Response r =
        api.post(
            STUDENTS + "/" + id + "/status-changes",
            owner,
            Map.of("toStatus", "WITHDRAWN", "effectiveOn", today.toString(), "reason", "이사"));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    Response detail = api.get(STUDENTS + "/" + id + "/detail", owner);
    assertThat((String) detail.json("$.student.withdrawnOn")).isEqualTo(today.toString());
    assertThat((String) detail.json("$.student.statusReason")).isEqualTo("이사");
    assertThat(
            api.post(STUDENTS + "/" + id + "/status-changes", owner, Map.of("toStatus", "GONE"))
                .status())
        .isEqualTo(400);
  }

  private String create(String name, String guardianPhone, List<Map<String, Object>> tuitions) {
    Response r =
        api.post(
            STUDENTS,
            owner,
            Map.of(
                "name",
                name,
                "guardian",
                Map.of("name", "보호자", "phone", guardianPhone),
                "tuitions",
                tuitions));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json("$.id");
  }

  private static String phone() {
    return "010-0000-" + (1000 + (int) (Math.random() * 8999));
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
