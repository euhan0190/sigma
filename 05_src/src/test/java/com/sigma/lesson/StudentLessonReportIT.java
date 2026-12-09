package com.sigma.lesson;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.ApiClient;
import com.sigma.support.ApiClient.Response;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 출결 관리 > 학생별 수업 현황: 기본 스케줄, 회차별 출결, 받은 수업 횟수. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class StudentLessonReportIT extends IntegrationTestSupport {

  @Autowired WebApplicationContext context;

  @Test
  @DisplayName("수강 중인 학생의 기간 조회: 기본 스케줄과 회차가 나오고 받은 수업 = 출석+지각+조퇴")
  void report() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    List<Map<String, Object>> classes =
        api.get("/api/v1/academy/class-groups", owner)
            .json("$[?(@.status == 'ACTIVE' && @.enrolled > 0 && @.scheduleText != '')]");
    assertThat(classes).isNotEmpty();
    String classId = (String) classes.getFirst().get("id");
    String className = (String) classes.getFirst().get("name");
    String studentId =
        api.get("/api/v1/academy/class-groups/" + classId + "/roster", owner).json("$[0].id");

    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    LocalDate from = today.minusDays(27);
    Response r =
        api.get(
            "/api/v1/academy/attendance/students/" + studentId + "?from=" + from + "&to=" + today,
            owner);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat((String) r.json("$.student.id")).isEqualTo(studentId);
    assertThat((List<String>) r.json("$.schedules[*].className")).contains(className);
    assertThat((List<?>) r.json("$.schedules[?(@.className == '" + className + "')].slots[*]"))
        .isNotEmpty();
    // 4주면 주 1회 이상 수업이 있다
    List<String> lessonClasses = r.json("$.days[*].lessons[*].className");
    assertThat(lessonClasses).contains(className);

    int attended = r.json("$.summary.attended");
    int present = r.json("$.summary.present");
    int late = r.json("$.summary.late");
    int earlyLeave = r.json("$.summary.earlyLeave");
    assertThat(attended).isEqualTo(present + late + earlyLeave);
    List<String> statuses = r.json("$.days[*].lessons[*].attendance");
    assertThat(
            statuses.stream()
                .filter(s -> s != null && List.of("PRESENT", "LATE", "EARLY_LEAVE").contains(s)))
        .hasSize(attended);

    // 기간은 최대 1년
    assertThat(
            api.get(
                    "/api/v1/academy/attendance/students/"
                        + studentId
                        + "?from="
                        + today.minusYears(2)
                        + "&to="
                        + today,
                    owner)
                .status())
        .isEqualTo(400);
    assertThat(
            api.get(
                    "/api/v1/academy/attendance/students/00000000-0000-0000-0000-000000000000?from="
                        + from
                        + "&to="
                        + today,
                    owner)
                .status())
        .isEqualTo(404);
  }
}
