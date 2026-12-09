package com.sigma.student;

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

/** 상담·입학 → 등록 전환: 상담 문의로 학생을 등록하면 문의가 학생과 연결되고 '등록 전환'이 된다. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class LeadConversionApiIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  private ApiClient api;
  private String owner;

  @BeforeEach
  void setUp() {
    api = new ApiClient(context);
    owner = api.loginToTenant("owner", "owner123!");
  }

  @Test
  @DisplayName("문의 번호로 보호자를 만들고, 문의는 등록 전환·학생 연결, 두 번은 등록할 수 없다")
  void convertLeadToStudent() {
    String phone =
        "010-6"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    String name = "상담생" + UUID.randomUUID().toString().substring(0, 6);
    Response lead =
        api.post(
            "/api/v1/academy/leads",
            owner,
            Map.of("studentName", name, "guardianName", "상담 보호자", "phone", phone, "grade", "중1"));
    assertThat(lead.status()).as(lead.body()).isEqualTo(201);
    String leadId = lead.body().replace("\"", "");

    Map<String, Object> body =
        Map.of("name", name, "grade", "중1", "guardian", Map.of("name", "상담 보호자"), "leadId", leadId);
    Response created = api.post("/api/v1/academy/students", owner, body);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    String studentId = created.json("$.id");
    assertThat((String) created.json("$.guardianPhone"))
        .endsWith(phone.substring(phone.length() - 4));

    Response leads = api.get("/api/v1/academy/leads", owner);
    assertThat((List<String>) leads.json("$[?(@.id == '" + leadId + "')].status"))
        .containsExactly("CONVERTED");
    assertThat((List<String>) leads.json("$[?(@.id == '" + leadId + "')].convertedStudentId"))
        .containsExactly(studentId);

    Response again = api.post("/api/v1/academy/students", owner, body);
    assertThat(again.status()).isEqualTo(409);

    // 문의 없이 보호자 연락처를 비우면 400
    Response noPhone =
        api.post(
            "/api/v1/academy/students",
            owner,
            Map.of("name", "번호없음", "guardian", Map.of("name", "보호자")));
    assertThat(noPhone.status()).isEqualTo(400);

    // 등록 전환된 문의를 지우면 상담 목록에서만 빠지고, 학생은 학생 관리에서 그대로 조회된다
    assertThat(api.delete("/api/v1/academy/leads/" + leadId, owner).status()).isEqualTo(204);
    assertThat((List<String>) api.get("/api/v1/academy/leads", owner).json("$[*].id"))
        .doesNotContain(leadId);
    Response detail = api.get("/api/v1/academy/students/" + studentId + "/detail", owner);
    assertThat(detail.status()).as(detail.body()).isEqualTo(200);
    assertThat((List<String>) api.get("/api/v1/academy/students", owner).json("$[*].id"))
        .contains(studentId);
  }
}
