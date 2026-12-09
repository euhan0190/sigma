package com.sigma.student;

import com.sigma.billing.StudentTuitions;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학생 상세(FR-AC-013), 개인정보 원문 조회(NFR-SEC-003), 휴원·복원·퇴원(FR-AC-014).
 *
 * <ul>
 *   <li>상세: 기본 정보·보호자(연락처는 마스킹)·수강 반(학생 수강료)·출결·청구·상담·성적·형제
 *   <li>휴원·퇴원: 진행 중인 반 배정을 그 날짜로 끝내고 학생 수강료도 그 달까지만 청구되게 끝낸다(이후 일괄 청구에서 빠짐)
 *   <li>복원: 재원생 한도를 다시 검사한다. 반 배정·수강료는 자동으로 되살리지 않는다(학원이 다시 정함)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/students/{id}")
class StudentDetailController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  record GuardianView(
      UUID id,
      String name,
      String phone,
      String relation,
      boolean isPrimary,
      boolean portalLinked,
      boolean receiveMarketing) {}

  record StudentInfo(
      UUID id,
      String studentNo,
      String name,
      String gender,
      String schoolName,
      String grade,
      String phone,
      String email,
      String status,
      LocalDate enrolledOn,
      LocalDate withdrawnOn,
      String statusReason,
      String memo,
      List<GuardianView> guardians) {}

  record ClassView(
      UUID id, String name, String teacher, long tuition, Long studentTuition, String schedule) {}

  record AttendanceView(LocalDate date, String className, String status) {}

  record InvoiceView(
      UUID id,
      String invoiceNo,
      String billingMonth,
      String title,
      long total,
      long paid,
      String status,
      LocalDate dueDate) {}

  record ConsultView(UUID id, String counselor, String channel, Instant at, String content) {}

  record ExamView(String name, String className, LocalDate date, Double score, double average) {}

  record Sibling(UUID id, String name, String grade) {}

  record Detail(
      StudentInfo student,
      List<ClassView> classes,
      List<AttendanceView> attendance,
      double attendanceRate,
      List<InvoiceView> invoices,
      List<ConsultView> consultNotes,
      List<ExamView> exams,
      List<Sibling> siblings) {}

  record Pii(String phone, List<Map<String, String>> guardians) {}

  record StatusChange(
      @NotNull(message = "변경할 상태를 선택하세요") @Pattern(regexp = "ENROLLED|PAUSED|WITHDRAWN")
          String toStatus,
      @NotNull(message = "적용일을 입력하세요") LocalDate effectiveOn,
      @Size(max = 500) String reason) {}

  record StatusHistory(
      String fromStatus,
      String toStatus,
      LocalDate effectiveOn,
      String reason,
      String changedBy,
      Instant at) {}

  record StatusResult(
      String status, int endedEnrollments, int endedTuitions, List<StatusHistory> history) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final StudentTuitions tuitions;
  private final AuditLogger audit;

  StudentDetailController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      StudentTuitions tuitions,
      AuditLogger audit) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.tuitions = tuitions;
    this.audit = audit;
  }

  @GetMapping("/detail")
  @Transactional(readOnly = true)
  Detail detail(@PathVariable UUID id) {
    guard.read(Permission.STUDENT_READ);
    StudentInfo info = info(id);
    LocalDate month = YearMonth.now(KST).atDay(1);

    List<ClassView> classes =
        jdbc.sql(
                """
                select cg.id, cg.name, m.display_name, cg.tuition_amount,
                       (select t.amount - t.discount_amount from student_tuition t
                         where t.student_id = e.student_id and t.class_group_id = cg.id
                           and t.start_month <= ? and (t.end_month is null or t.end_month >= ?)
                         order by t.start_month desc limit 1) as student_tuition,
                       (select string_agg(
                                 (array['월','화','수','목','금','토','일'])[cs.day_of_week] || ' '
                                 || to_char(cs.start_time, 'HH24:MI') || '-' || to_char(cs.end_time, 'HH24:MI'),
                                 ', ' order by cs.day_of_week, cs.start_time)
                          from class_schedule cs where cs.class_group_id = cg.id and cs.valid_to is null) as schedule
                  from enrollment e
                  join class_group cg on cg.id = e.class_group_id
                  left join tenant_member m on m.id = cg.teacher_member_id
                 where e.student_id = ? and e.end_date is null
                 order by cg.name
                """)
            .params(month, month, id)
            .query(
                (rs, i) ->
                    new ClassView(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getLong(4),
                        rs.getObject(5, Long.class),
                        rs.getString(6)))
            .list();

    List<AttendanceView> attendance =
        jdbc.sql(
                """
                select (l.starts_at at time zone 'Asia/Seoul')::date, coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), a.status
                  from attendance a join lesson l on l.id = a.lesson_id left join class_group cg on cg.id = l.class_group_id
                 where a.student_id = ?
                 order by l.starts_at desc
                 limit 200
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new AttendanceView(
                        rs.getObject(1, LocalDate.class), rs.getString(2), rs.getString(3)))
            .list();
    double rate =
        jdbc.sql(
                """
                select coalesce(100.0 * count(*) filter (where status in ('PRESENT','LATE','EARLY_LEAVE'))
                                / nullif(count(*), 0), 0)
                  from attendance where student_id = ?
                """)
            .param(id)
            .query(Double.class)
            .single();

    List<InvoiceView> invoices =
        jdbc.sql(
                """
                select id, invoice_no, billing_month, title, total_amount, paid_amount, status, due_date
                  from invoice where student_id = ? order by coalesce(billing_month, issued_at::date) desc, invoice_no desc
                """)
            .param(id)
            .query(
                (rs, i) -> {
                  LocalDate bm = rs.getObject(3, LocalDate.class);
                  return new InvoiceView(
                      rs.getObject(1, UUID.class),
                      rs.getString(2),
                      bm == null ? "-" : YearMonth.from(bm).toString(),
                      rs.getString(4),
                      rs.getLong(5),
                      rs.getLong(6),
                      rs.getString(7),
                      rs.getObject(8, LocalDate.class));
                })
            .list();

    List<ConsultView> notes =
        jdbc.sql(
                """
                select n.id, m.display_name, n.channel, n.consulted_at, n.content
                  from consultation_note n left join tenant_member m on m.id = n.counselor_member_id
                 where n.student_id = ? order by n.consulted_at desc
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new ConsultView(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getTimestamp(4).toInstant(),
                        rs.getString(5)))
            .list();

    List<ExamView> exams =
        jdbc.sql(
                """
                select x.name, cg.name, x.exam_date, s.score::float8,
                       coalesce((select avg(o.score)::float8 from exam_score o where o.exam_id = x.id and o.score is not null), 0)
                  from exam_score s join exam x on x.id = s.exam_id join class_group cg on cg.id = x.class_group_id
                 where s.student_id = ?
                 order by x.exam_date desc
                 limit 20
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new ExamView(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getObject(3, LocalDate.class),
                        rs.getObject(4, Double.class),
                        rs.getDouble(5)))
            .list();

    List<Sibling> siblings =
        jdbc.sql(
                """
                select distinct o.id, o.name, o.grade from student_guardian sg
                  join student_guardian og on og.guardian_id = sg.guardian_id and og.student_id <> sg.student_id
                  join student o on o.id = og.student_id
                 where sg.student_id = ?
                 order by o.name
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new Sibling(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
            .list();

    return new Detail(info, classes, attendance, rate, invoices, notes, exams, siblings);
  }

  /** 연락처 원문 조회. 조회 기록을 감사 로그에 남긴다. */
  @GetMapping("/pii")
  @Transactional(readOnly = true)
  Pii pii(@PathVariable UUID id) {
    CurrentUser user = guard.read(Permission.STUDENT_PII_READ);
    // 연락처가 없는 학생도 있으므로 값(null 가능)을 레코드로 감싸 행 존재 여부와 구분한다
    record Phone(byte[] enc) {}
    Phone phone =
        jdbc.sql("select phone_enc from student where id = ?")
            .param(id)
            .query((rs, i) -> new Phone(rs.getBytes(1)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    List<Map<String, String>> guardians =
        jdbc.sql(
                """
                select g.id, g.phone_enc from student_guardian sg join guardian g on g.id = sg.guardian_id
                 where sg.student_id = ? order by sg.is_primary desc
                """)
            .param(id)
            .query(
                (rs, i) ->
                    Map.of(
                        "id",
                        rs.getObject(1, UUID.class).toString(),
                        "phone",
                        cipher.decrypt(rs.getBytes(2))))
            .list();
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STUDENT_PII_READ",
        "STUDENT",
        id,
        Map.of());
    return new Pii(phone.enc() == null ? null : cipher.decrypt(phone.enc()), guardians);
  }

  /** 휴원·복원·퇴원 */
  @PostMapping("/status-changes")
  @Transactional
  StatusResult changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    String from =
        jdbc.sql("select status from student where id = ? for update")
            .param(id)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    if (from.equals(r.toStatus())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 같은 상태입니다.");
    }
    String reason = r.reason() == null || r.reason().isBlank() ? null : r.reason().strip();
    int endedEnrollments = 0;
    int endedTuitions = 0;
    if ("ENROLLED".equals(r.toStatus())) {
      Integer limit = guard.limit(user.tenantId(), "STUDENT_LIMIT");
      long enrolled =
          jdbc.sql("select count(*) from student where status = 'ENROLLED'")
              .query(Long.class)
              .single();
      if (limit != null && enrolled >= limit) {
        throw new BusinessException(
            ErrorCode.STUDENT_LIMIT_EXCEEDED,
            "현재 요금제의 재원생 한도 " + limit + "명을 초과합니다. 요금제를 업그레이드하세요.");
      }
      jdbc.sql(
              "update student set status = 'ENROLLED', withdrawn_on = null, withdraw_reason = null where id = ?")
          .param(id)
          .update();
    } else {
      endedEnrollments =
          jdbc.sql(
                  """
                  update enrollment set end_date = greatest(start_date, ?), end_reason = ?
                   where student_id = ? and end_date is null
                  """)
              .params(r.effectiveOn(), "PAUSED".equals(r.toStatus()) ? "휴원" : "퇴원", id)
              .update();
      endedTuitions = tuitions.endAll(id, r.effectiveOn(), user.memberId());
      boolean withdrawn = "WITHDRAWN".equals(r.toStatus());
      jdbc.sql("update student set status = ?, withdrawn_on = ?, withdraw_reason = ? where id = ?")
          .params(r.toStatus(), withdrawn ? r.effectiveOn() : null, reason, id)
          .update();
    }
    jdbc.sql(
            """
            insert into student_status_history (tenant_id, student_id, from_status, to_status, effective_on, reason, changed_by)
            values (?, ?, ?, ?, ?, ?, ?)
            """)
        .params(user.tenantId(), id, from, r.toStatus(), r.effectiveOn(), reason, user.userId())
        .update();
    return new StatusResult(r.toStatus(), endedEnrollments, endedTuitions, history(id));
  }

  @GetMapping("/status-history")
  @Transactional(readOnly = true)
  List<StatusHistory> statusHistory(@PathVariable UUID id) {
    guard.read(Permission.STUDENT_READ);
    info(id);
    return history(id);
  }

  private List<StatusHistory> history(UUID id) {
    return jdbc.sql(
            """
            select h.from_status, h.to_status, h.effective_on, h.reason, u.name, h.created_at
              from student_status_history h left join user_account u on u.id = h.changed_by
             where h.student_id = ? order by h.created_at desc, h.id desc
            """)
        .param(id)
        .query(
            (rs, i) ->
                new StatusHistory(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getObject(3, LocalDate.class),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getTimestamp(6).toInstant()))
        .list();
  }

  private StudentInfo info(UUID id) {
    List<GuardianView> guardians =
        jdbc.sql(
                """
                select g.id, g.name, g.phone_enc, sg.relation, sg.is_primary, g.user_id is not null, g.receive_marketing
                  from student_guardian sg join guardian g on g.id = sg.guardian_id
                 where sg.student_id = ? order by sg.is_primary desc, g.name
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new GuardianView(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        formatted(rs.getBytes(3)),
                        rs.getString(4),
                        rs.getBoolean(5),
                        rs.getBoolean(6),
                        rs.getBoolean(7)))
            .list();
    return jdbc.sql(
            """
            select id, student_no, name, gender, school_name, grade, phone_enc, email, status, enrolled_on, withdrawn_on,
                   withdraw_reason, memo
              from student where id = ?
            """)
        .param(id)
        .query(
            (rs, i) ->
                new StudentInfo(
                    id,
                    rs.getString("student_no"),
                    rs.getString("name"),
                    rs.getString("gender"),
                    rs.getString("school_name"),
                    rs.getString("grade"),
                    masked(rs.getBytes("phone_enc")),
                    rs.getString("email"),
                    rs.getString("status"),
                    rs.getObject("enrolled_on", LocalDate.class),
                    rs.getObject("withdrawn_on", LocalDate.class),
                    rs.getString("withdraw_reason"),
                    rs.getString("memo"),
                    guardians))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
  }

  /** 보호자 연락처는 가리지 않고 보여 준다 (010-1234-5678) */
  private String formatted(byte[] enc) {
    return enc == null ? null : Masking.phoneFormatted(cipher.decrypt(enc));
  }

  private String masked(byte[] enc) {
    return enc == null ? null : Masking.phone(cipher.decrypt(enc));
  }
}
