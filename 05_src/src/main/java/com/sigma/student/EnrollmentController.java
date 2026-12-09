package com.sigma.student;

import com.sigma.billing.StudentTuitions;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 등록한 학생의 반 배정·해제 (FR-AC-032). 학생 수정 화면과 반 화면(수강생 추가)에서 쓴다.
 *
 * <p>배정할 때 수강료는 반 기본 수강료로 새로 만들거나(NEW), 반 없이 등록해 둔 수강료 항목에 반을 연결하거나(LINK), 두지 않는다(NONE). 해제할 때는 그 반
 * 수강료를 이번 달까지만 청구하도록 끝낼 수 있다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class EnrollmentController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  enum TuitionMode {
    NEW,
    LINK,
    NONE
  }

  /** amount: NEW일 때 이 학생의 월 수강료(비우면 반 기본 수강료) */
  record EnrollRequest(
      @NotNull UUID classGroupId,
      TuitionMode tuition,
      UUID tuitionId,
      @PositiveOrZero Long amount) {}

  /** 학생의 반 월 수강료. null이면 반 기본 수강료로 되돌린다 */
  record AmountRequest(@PositiveOrZero Long amount) {}

  record EndRequest(Boolean endTuition) {}

  /** tuitionAmount: 이 반 월 수강료(최종, 개별 할인 전). 수강료 항목이 없으면 null */
  record EnrollmentRow(
      UUID id,
      UUID classGroupId,
      String name,
      LocalDate startDate,
      String schedule,
      long defaultAmount,
      Long tuitionAmount,
      long discount) {}

  /** amounts: 학생별 월 수강료 (없는 학생은 반 기본 수강료) */
  record AddStudents(
      @NotEmpty @Size(max = 500) List<UUID> studentIds,
      Boolean withTuition,
      Map<UUID, Long> amounts) {}

  record AddResult(int enrolled, List<String> skipped) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final Enrollments enrollments;
  private final StudentTuitions tuitions;

  EnrollmentController(
      DataSource dataSource, AccessGuard guard, Enrollments enrollments, StudentTuitions tuitions) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.enrollments = enrollments;
    this.tuitions = tuitions;
  }

  /** 학생이 지금 수강 중인 반 */
  @GetMapping("/students/{studentId}/enrollments")
  @Transactional(readOnly = true)
  List<EnrollmentRow> list(@PathVariable UUID studentId) {
    guard.read(Permission.STUDENT_READ);
    return jdbc.sql(
            """
            select e.id, cg.id as class_group_id, cg.name, e.start_date,
                   (select string_agg(
                             (array['','월','화','수','목','금','토','일'])[cs.day_of_week + 1] || ' '
                               || to_char(cs.start_time, 'HH24:MI'), ', ' order by cs.day_of_week, cs.start_time)
                      from class_schedule cs
                     where cs.class_group_id = cg.id and (cs.valid_to is null or cs.valid_to >= current_date)) as schedule,
                   cg.tuition_amount, t.amount, t.discount_amount
              from enrollment e join class_group cg on cg.id = e.class_group_id
              left join lateral (
                select amount, discount_amount from student_tuition t
                 where t.student_id = e.student_id and t.class_group_id = e.class_group_id
                   and (t.end_month is null or t.end_month >= date_trunc('month', current_date)::date)
                 order by t.start_month desc limit 1) t on true
             where e.student_id = ? and e.end_date is null
             order by cg.name
            """)
        .param(studentId)
        .query(
            (rs, i) ->
                new EnrollmentRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("class_group_id", UUID.class),
                    rs.getString("name"),
                    rs.getObject("start_date", LocalDate.class),
                    rs.getString("schedule"),
                    rs.getLong("tuition_amount"),
                    rs.getObject("amount", Long.class),
                    rs.getLong("discount_amount")))
        .list();
  }

  @PostMapping("/students/{studentId}/enrollments")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID enroll(@PathVariable UUID studentId, @Valid @RequestBody EnrollRequest r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    requireEnrolledStudent(studentId);
    UUID enrollmentId = enrollments.enroll(user.tenantId(), studentId, r.classGroupId(), today());
    TuitionMode mode = r.tuition() == null ? TuitionMode.NEW : r.tuition();
    switch (mode) {
      case NEW -> {
        tuitions.ensureForEnrollment(
            user.tenantId(), studentId, r.classGroupId(), enrollmentId, user.memberId());
        if (r.amount() != null) {
          tuitions.setClassAmount(
              user.tenantId(),
              studentId,
              r.classGroupId(),
              enrollmentId,
              r.amount(),
              user.memberId());
        }
      }
      case LINK -> {
        if (r.tuitionId() == null) {
          throw new BusinessException(ErrorCode.VALIDATION_FAILED, "연결할 수강료 항목을 고르세요.");
        }
        tuitions.linkToClass(
            studentId, r.tuitionId(), r.classGroupId(), enrollmentId, user.memberId());
      }
      case NONE -> {}
    }
    return enrollmentId;
  }

  /** 이 반 월 수강료를 학생별로 정한다 (반 기본 수강료가 기본값, 수기로 정한 금액이 최종 금액) */
  @PutMapping("/students/{studentId}/enrollments/{id}/tuition")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void setAmount(
      @PathVariable UUID studentId, @PathVariable UUID id, @Valid @RequestBody AmountRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    UUID classGroupId =
        jdbc.sql(
                "select class_group_id from enrollment where id = ? and student_id = ? and end_date is null")
            .params(id, studentId)
            .query(UUID.class)
            .optional()
            .orElseThrow(
                () -> new BusinessException(ErrorCode.NOT_FOUND, "수강 중인 반 배정을 찾을 수 없습니다."));
    tuitions.setClassAmount(
        user.tenantId(), studentId, classGroupId, id, r.amount(), user.memberId());
  }

  /** 반 배정 해제: 오늘까지 수강한 것으로 끝낸다 */
  @PostMapping("/students/{studentId}/enrollments/{id}/end")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void end(@PathVariable UUID studentId, @PathVariable UUID id, @RequestBody EndRequest r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    UUID classGroupId =
        jdbc.sql(
                """
                update enrollment set end_date = greatest(start_date, ?), end_reason = '반 배정 해제', updated_at = now()
                 where id = ? and student_id = ? and end_date is null
                returning class_group_id
                """)
            .params(today(), id, studentId)
            .query(UUID.class)
            .optional()
            .orElseThrow(
                () -> new BusinessException(ErrorCode.NOT_FOUND, "수강 중인 반 배정을 찾을 수 없습니다."));
    if (r.endTuition() == null || r.endTuition()) {
      tuitions.endForClass(studentId, classGroupId, user.memberId());
    }
  }

  /** 반 화면에서 수강생 여러 명을 한 번에 배정한다. 이미 배정된 학생·재원생이 아닌 학생은 건너뛴다 */
  @PostMapping("/class-groups/{classGroupId}/students")
  @Transactional
  AddResult addStudents(@PathVariable UUID classGroupId, @Valid @RequestBody AddStudents r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    boolean withTuition = r.withTuition() == null || r.withTuition();
    LocalDate today = today();
    int enrolled = 0;
    List<String> skipped = new ArrayList<>();
    for (UUID studentId : new LinkedHashSet<>(r.studentIds())) {
      record Row(String name, String status) {}
      Row s =
          jdbc.sql("select name, status from student where id = ?")
              .param(studentId)
              .query((rs, i) -> new Row(rs.getString(1), rs.getString(2)))
              .optional()
              .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
      if (!"ENROLLED".equals(s.status())) {
        skipped.add(s.name() + " (재원생 아님)");
        continue;
      }
      if (enrollments.isEnrolled(studentId, classGroupId)) {
        skipped.add(s.name() + " (이미 수강 중)");
        continue;
      }
      UUID enrollmentId = enrollments.enroll(user.tenantId(), studentId, classGroupId, today);
      if (withTuition) {
        tuitions.ensureForEnrollment(
            user.tenantId(), studentId, classGroupId, enrollmentId, user.memberId());
        Long amount = r.amounts() == null ? null : r.amounts().get(studentId);
        if (amount != null) {
          tuitions.setClassAmount(
              user.tenantId(), studentId, classGroupId, enrollmentId, amount, user.memberId());
        }
      }
      enrolled++;
    }
    return new AddResult(enrolled, skipped);
  }

  private void requireEnrolledStudent(UUID studentId) {
    String status =
        jdbc.sql("select status from student where id = ?")
            .param(studentId)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    if (!"ENROLLED".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "재원 중인 학생만 반에 배정할 수 있습니다.");
    }
  }

  private static LocalDate today() {
    return LocalDate.now(KST);
  }
}
