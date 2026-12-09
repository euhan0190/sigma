package com.sigma.agent;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.Permission;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * AI 에이전트가 부르는 조회 도구. 모두 읽기 전용이고 학원 트랜잭션(RLS) 안에서 돈다. 학생 연락처·생년월일 같은 개인정보는 돌려주지 않는다.
 *
 * <p>도구마다 필요한 권한이 있어, 사용자가 가진 권한의 도구만 AI에게 알려 주고 실행한다. 학생 리포트 안의 출결·학습·상담·수납 항목도 각 권한이 있을 때만 채운다.
 */
@Component
public class AgentTools {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final int MAX_DAYS = 366;

  /**
   * @param args AI에게 보여 줄 인자 설명 (JSON 모양)
   */
  record Tool(String name, String description, String args, Permission permission) {}

  static final List<Tool> TOOLS =
      List.of(
          new Tool(
              "academy_overview",
              "학원 전체 현황: 재원·휴원·퇴원 학생 수, 이번 달 등록·퇴원, 운영 중인 반, 이번 달 수업·출결 집계, 상담 유입, (매출 권한이 있으면) 이번 달 청구·수납·미납",
              "{}",
              Permission.REPORT_OPERATION),
          new Tool(
              "monthly_trend",
              "최근 N개월 월별 추이: 월말 재원생, 등록, 퇴원, 출석률, (매출 권한이 있으면) 청구액·수납액",
              "{\"months\": 1~12 (기본 6)}",
              Permission.REPORT_OPERATION),
          new Tool(
              "class_stats",
              "운영 중인 반별 현황: 과목, 담당 강사, 학년, 정원·수강생, 기간 내 출석률, 시험 평균(%), 과제 완료율",
              "{\"from\": \"YYYY-MM-DD\", \"to\": \"YYYY-MM-DD\"} (기본 최근 30일)",
              Permission.REPORT_OPERATION),
          new Tool(
              "find_students",
              "학생 찾기: 이름 일부, 학년, 상태, 반 이름으로 검색 (최대 40명). 학생 리포트를 만들 때 먼저 studentId를 찾는다",
              "{\"query\": \"이름 일부\", \"grade\": \"중2\", \"status\": \"ENROLLED|PAUSED|WITHDRAWN\", \"className\": \"반 이름 일부\"} (모두 선택)",
              Permission.STUDENT_READ),
          new Tool(
              "student_report",
              "학생 한 명의 기간 리포트 재료: 기본 정보, 수강 반, 출결 집계와 결석·지각 날짜, 시험 성적(반 평균 포함), 과제 제출, AI 학습지 점수, 단원평가·재시험, 학습 기록, 성취도 메모, 최근 상담, 미납 청구서",
              "{\"studentId\": \"uuid\", \"from\": \"YYYY-MM-DD\", \"to\": \"YYYY-MM-DD\"} (기간 기본 최근 90일)",
              Permission.STUDENT_READ),
          new Tool(
              "attendance_alerts",
              "기간 동안 결석·지각·조퇴가 있는 재원생 (많은 순 최대 30명)",
              "{\"days\": 7~180 (기본 30)}",
              Permission.ATTENDANCE_READ),
          new Tool(
              "learning_alerts",
              "학습 관리가 필요한 재원생: 기간 시험 평균 70% 미만, 마감 지난 미제출·미완료 과제, 재시험 필요 단원 (최대 30명)",
              "{\"days\": 14~365 (기본 60)}",
              Permission.LEARNING_READ),
          new Tool(
              "unpaid_invoices",
              "미납(미수납·부분 수납) 청구서를 학생별로 모은 목록과 합계, 연체(납부 기한 지남) 여부",
              "{}",
              Permission.BILLING_READ));

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;

  AgentTools(DataSource dataSource, PlatformTransactionManager transactionManager) {
    this.jdbc = JdbcClient.create(dataSource);
    this.tx = new TransactionTemplate(transactionManager);
    this.tx.setReadOnly(true);
  }

  static List<Tool> available(Set<Permission> granted) {
    return TOOLS.stream().filter(t -> granted.contains(t.permission())).toList();
  }

  /** 도구 실행. 없는 도구·권한 없는 도구·잘못된 인자는 VALIDATION_FAILED (AI에게 오류로 돌려준다) */
  Object run(String name, JsonNode args, Set<Permission> granted) {
    Tool tool =
        TOOLS.stream()
            .filter(t -> t.name().equals(name))
            .findFirst()
            .orElseThrow(() -> invalid("없는 도구입니다: " + name));
    if (!granted.contains(tool.permission())) {
      throw invalid("이 사용자는 " + name + " 도구를 쓸 권한이 없습니다.");
    }
    return tx.execute(
        status ->
            switch (name) {
              case "academy_overview" -> overview(granted);
              case "monthly_trend" -> monthlyTrend(intArg(args, "months", 6, 1, 12), granted);
              case "class_stats" -> classStats(range(args, 30));
              case "find_students" -> findStudents(args);
              case "student_report" -> studentReport(args, granted);
              case "attendance_alerts" -> attendanceAlerts(intArg(args, "days", 30, 7, 180));
              case "learning_alerts" -> learningAlerts(intArg(args, "days", 60, 14, 365));
              case "unpaid_invoices" -> unpaidInvoices();
              default -> throw invalid("없는 도구입니다: " + name);
            });
  }

  /** 학원이 정한 학생 리포트 작성 지침 (없으면 기본 지침을 쓴다) */
  Optional<String> reportPrompt() {
    return Optional.ofNullable(
            tx.execute(
                status ->
                    jdbc.sql("select report_prompt from tenant_agent_setting")
                        .query(String.class)
                        .optional()
                        .orElse(null)))
        .filter(s -> !s.isBlank());
  }

  // ---------------------------------------------------------------------
  // 학원 현황
  // ---------------------------------------------------------------------
  private Map<String, Object> overview(Set<Permission> granted) {
    LocalDate today = LocalDate.now(KST);
    YearMonth month = YearMonth.from(today);
    LocalDate first = month.atDay(1);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("today", today.toString());
    out.put(
        "students",
        jdbc.sql(
                """
                select count(*) filter (where status = 'ENROLLED') as enrolled,
                       count(*) filter (where status = 'PAUSED') as paused,
                       count(*) filter (where status = 'WITHDRAWN') as withdrawn,
                       count(*) filter (where enrolled_on >= ?) as joined_this_month,
                       count(*) filter (where withdrawn_on >= ?) as left_this_month
                  from student
                """)
            .params(first, first)
            .query()
            .singleRow());
    out.put(
        "studentsByGrade",
        rows(
            "select coalesce(grade, '미지정') as grade, count(*) as students from student where status = 'ENROLLED' group by 1 order by 1"));
    out.put(
        "classes",
        jdbc.sql(
                """
                select count(*) filter (where status = 'ACTIVE') as active_classes,
                       (select count(*) from enrollment e join student s on s.id = e.student_id
                         where e.end_date is null and s.status = 'ENROLLED') as active_enrollments
                  from class_group
                """)
            .query()
            .singleRow());
    out.put(
        "lessonsThisMonth",
        jdbc.sql(
                """
                select count(*) filter (where status <> 'CANCELED') as scheduled,
                       count(*) filter (where status = 'CANCELED') as canceled,
                       count(*) filter (where type = 'MAKEUP') as makeup
                  from lesson where (starts_at at time zone 'Asia/Seoul')::date between ? and ?
                """)
            .params(first, today)
            .query()
            .singleRow());
    out.put("attendanceThisMonth", attendanceCounts(first, today, null));
    out.put(
        "consultationLeadsThisMonth",
        jdbc.sql(
                """
                select count(*) as total, count(*) filter (where status = 'CONVERTED') as converted,
                       count(*) filter (where status in ('NEW', 'SCHEDULED')) as open
                  from consultation_lead where hidden_at is null and (created_at at time zone 'Asia/Seoul')::date >= ?
                """)
            .param(first)
            .query()
            .singleRow());
    if (granted.contains(Permission.REPORT_SALES) || granted.contains(Permission.BILLING_READ)) {
      out.put("billingThisMonth", sales(month));
      out.put(
          "outstanding",
          jdbc.sql(
                  """
                  select count(*) as invoices, coalesce(sum(total_amount - paid_amount), 0) as amount,
                         count(*) filter (where due_date < ?) as overdue_invoices,
                         coalesce(sum(total_amount - paid_amount) filter (where due_date < ?), 0) as overdue_amount
                    from invoice where status in ('UNPAID', 'PARTIAL')
                  """)
              .params(today, today)
              .query()
              .singleRow());
    }
    return out;
  }

  private List<Map<String, Object>> monthlyTrend(int months, Set<Permission> granted) {
    boolean withSales =
        granted.contains(Permission.REPORT_SALES) || granted.contains(Permission.BILLING_READ);
    YearMonth now = YearMonth.now(KST);
    List<Map<String, Object>> out = new ArrayList<>();
    for (int i = months - 1; i >= 0; i--) {
      YearMonth ym = now.minusMonths(i);
      LocalDate first = ym.atDay(1);
      LocalDate last = ym.atEndOfMonth();
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("month", ym.toString());
      row.putAll(
          jdbc.sql(
                  """
                  select count(*) filter (where enrolled_on <= ? and (withdrawn_on is null or withdrawn_on > ?) and status <> 'PAUSED') as enrolled_at_month_end,
                         count(*) filter (where enrolled_on between ? and ?) as joined,
                         count(*) filter (where withdrawn_on between ? and ?) as left_count
                    from student
                  """)
              .params(last, last, first, last, first, last)
              .query()
              .singleRow());
      row.put("attendanceRatePct", attendanceCounts(first, last, null).get("attendanceRatePct"));
      if (withSales) {
        row.putAll(sales(ym));
      }
      out.add(row);
    }
    return out;
  }

  private Map<String, Object> sales(YearMonth ym) {
    LocalDate first = ym.atDay(1);
    LocalDate last = ym.atEndOfMonth();
    return jdbc.sql(
            """
            select coalesce(sum(total_amount), 0) as billed, coalesce(sum(discount_amount), 0) as discount,
                   coalesce((select sum(p.amount) from tuition_payment p
                              where p.status in ('PAID', 'PARTIALLY_REFUNDED')
                                and (p.paid_at at time zone 'Asia/Seoul')::date between ? and ?), 0) as paid
              from invoice where status <> 'CANCELED'
               and coalesce(billing_month, (issued_at at time zone 'Asia/Seoul')::date) between ? and ?
            """)
        .params(first, last, first, last)
        .query()
        .singleRow();
  }

  /** 기간 출결 집계. 출석률 = (출석+지각+조퇴) / 체크한 출결(공결 제외) */
  private Map<String, Object> attendanceCounts(LocalDate from, LocalDate to, UUID studentId) {
    Map<String, Object> row =
        jdbc.sql(
                """
                select count(*) filter (where a.status = 'PRESENT') as present,
                       count(*) filter (where a.status = 'LATE') as late,
                       count(*) filter (where a.status = 'EARLY_LEAVE') as early_leave,
                       count(*) filter (where a.status = 'ABSENT') as absent,
                       count(*) filter (where a.status = 'EXCUSED') as excused
                  from attendance a join lesson l on l.id = a.lesson_id
                 where (l.starts_at at time zone 'Asia/Seoul')::date between ? and ?
                   and (cast(? as uuid) is null or a.student_id = ?)
                """)
            .params(from, to, studentId, studentId)
            .query()
            .singleRow();
    long attended = num(row, "present") + num(row, "late") + num(row, "early_leave");
    long checked = attended + num(row, "absent");
    Map<String, Object> out = new LinkedHashMap<>(row);
    out.put("attendanceRatePct", checked == 0 ? null : pct(attended, checked));
    return out;
  }

  private List<Map<String, Object>> classStats(LocalDate[] range) {
    return jdbc.sql(
            """
            select cg.name as class_name, s.name as subject, coalesce(m.display_name, '') as teacher, cg.grade,
                   cg.capacity,
                   (select count(*) from enrollment e where e.class_group_id = cg.id and e.end_date is null) as students,
                   (select count(*) from lesson l where l.class_group_id = cg.id and l.status <> 'CANCELED'
                       and (l.starts_at at time zone 'Asia/Seoul')::date between ? and ?) as lessons,
                   (select round(100.0 * count(*) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE'))
                                 / nullif(count(*) filter (where a.status <> 'EXCUSED'), 0), 1)
                      from attendance a join lesson l on l.id = a.lesson_id
                     where l.class_group_id = cg.id and (l.starts_at at time zone 'Asia/Seoul')::date between ? and ?) as attendance_rate_pct,
                   (select round(avg(100.0 * es.score / nullif(x.max_score, 0)), 1)
                      from exam x join exam_score es on es.exam_id = x.id
                     where x.class_group_id = cg.id and es.score is not null and x.exam_date between ? and ?) as exam_avg_pct,
                   (select round(100.0 * count(*) filter (where sb.status = 'COMPLETED') / nullif(count(*), 0), 1)
                      from assignment asg join assignment_submission sb on sb.assignment_id = asg.id
                     where asg.class_group_id = cg.id and (asg.created_at at time zone 'Asia/Seoul')::date between ? and ?) as assignment_completed_pct
              from class_group cg
              join course c on c.id = cg.course_id
              join subject s on s.id = c.subject_id
              left join tenant_member m on m.id = cg.teacher_member_id
             where cg.status = 'ACTIVE'
             order by s.name, cg.name
            """)
        .params(range[0], range[1], range[0], range[1], range[0], range[1], range[0], range[1])
        .query()
        .listOfRows();
  }

  // ---------------------------------------------------------------------
  // 학생
  // ---------------------------------------------------------------------
  private List<Map<String, Object>> findStudents(JsonNode args) {
    String query = text(args, "query");
    String grade = text(args, "grade");
    String status = text(args, "status");
    String className = text(args, "className");
    return jdbc.sql(
            """
            select st.id as student_id, st.name, st.student_no, st.grade, st.school_name, st.status,
                   (select string_agg(cg.name, ', ' order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                     where e.student_id = st.id and e.end_date is null) as classes
              from student st
             where (cast(? as text) is null or st.name ilike '%' || cast(? as text) || '%')
               and (cast(? as text) is null or st.grade = ?)
               and (cast(? as text) is null or st.status = ?)
               and (cast(? as text) is null or exists (
                     select 1 from enrollment e join class_group cg on cg.id = e.class_group_id
                      where e.student_id = st.id and e.end_date is null and cg.name ilike '%' || cast(? as text) || '%'))
             order by case st.status when 'ENROLLED' then 0 when 'PAUSED' then 1 else 2 end, st.name
             limit 40
            """)
        .params(query, query, grade, grade, status, status, className, className)
        .query()
        .listOfRows();
  }

  private Map<String, Object> studentReport(JsonNode args, Set<Permission> granted) {
    String idText = text(args, "studentId");
    UUID studentId;
    try {
      studentId = UUID.fromString(idText == null ? "" : idText);
    } catch (IllegalArgumentException ex) {
      throw invalid("studentId가 올바르지 않습니다. find_students로 먼저 학생을 찾으세요.");
    }
    LocalDate[] range = range(args, 90);
    LocalDate from = range[0];
    LocalDate to = range[1];
    Map<String, Object> profile =
        jdbc
            .sql(
                """
                select id as student_id, name, student_no, grade, school_name, status, enrolled_on, withdrawn_on,
                       withdraw_reason, memo
                  from student where id = ?
                """)
            .param(studentId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> invalid("학생을 찾지 못했습니다: " + idText));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("period", Map.of("from", from.toString(), "to", to.toString()));
    out.put("student", profile);
    out.put(
        "classes",
        jdbc.sql(
                """
                select cg.name as class_name, s.name as subject, coalesce(m.display_name, '') as teacher,
                       e.start_date, e.end_date, e.end_reason
                  from enrollment e
                  join class_group cg on cg.id = e.class_group_id
                  join course c on c.id = cg.course_id
                  join subject s on s.id = c.subject_id
                  left join tenant_member m on m.id = cg.teacher_member_id
                 where e.student_id = ? and e.start_date <= ? and (e.end_date is null or e.end_date >= ?)
                 order by e.start_date
                """)
            .params(studentId, to, from)
            .query()
            .listOfRows());

    if (granted.contains(Permission.ATTENDANCE_READ)) {
      Map<String, Object> attendance = attendanceCounts(from, to, studentId);
      attendance.put(
          "notPresentDays",
          jdbc.sql(
                  """
                  select (l.starts_at at time zone 'Asia/Seoul')::date as date, coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end) as class_name, a.status, a.memo
                    from attendance a join lesson l on l.id = a.lesson_id left join class_group cg on cg.id = l.class_group_id
                   where a.student_id = ? and a.status <> 'PRESENT'
                     and (l.starts_at at time zone 'Asia/Seoul')::date between ? and ?
                   order by l.starts_at desc limit 30
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
      out.put("attendance", attendance);
    }

    if (granted.contains(Permission.LEARNING_READ)) {
      out.put(
          "exams",
          jdbc.sql(
                  """
                  select x.exam_date, x.name as exam, cg.name as class_name, es.score, x.max_score,
                         (select round(avg(o.score), 1) from exam_score o where o.exam_id = x.id and o.score is not null) as class_avg,
                         (select count(*) from exam_score o where o.exam_id = x.id and o.score is not null) as takers,
                         es.comment
                    from exam_score es join exam x on x.id = es.exam_id join class_group cg on cg.id = x.class_group_id
                   where es.student_id = ? and x.exam_date between ? and ?
                   order by x.exam_date
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
      Map<String, Object> assignments =
          new LinkedHashMap<>(
              jdbc.sql(
                      """
                      select count(*) as total,
                             count(*) filter (where sb.status = 'COMPLETED') as completed,
                             count(*) filter (where sb.status = 'SUBMITTED') as submitted,
                             count(*) filter (where sb.status = 'INCOMPLETE') as incomplete,
                             count(*) filter (where sb.status = 'NOT_SUBMITTED') as not_submitted
                        from assignment_submission sb join assignment a on a.id = sb.assignment_id
                       where sb.student_id = ? and (a.created_at at time zone 'Asia/Seoul')::date between ? and ?
                      """)
                  .params(studentId, from, to)
                  .query()
                  .singleRow());
      assignments.put(
          "missed",
          jdbc.sql(
                  """
                  select a.title, (a.due_at at time zone 'Asia/Seoul')::date as due, sb.status, sb.feedback
                    from assignment_submission sb join assignment a on a.id = sb.assignment_id
                   where sb.student_id = ? and sb.status in ('NOT_SUBMITTED', 'INCOMPLETE')
                     and (a.created_at at time zone 'Asia/Seoul')::date between ? and ?
                   order by a.due_at desc nulls last limit 15
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
      out.put("assignments", assignments);
      out.put(
          "aiWorksheets",
          jdbc.sql(
                  """
                  select count(*) as sent, count(*) filter (where status = 'GRADED') as graded,
                         count(*) filter (where status = 'SENT') as not_submitted,
                         round(avg(100.0 * score / nullif(max_score, 0)) filter (where status = 'GRADED'), 1) as avg_score_pct
                    from worksheet_assignment
                   where student_id = ? and (sent_at at time zone 'Asia/Seoul')::date between ? and ?
                  """)
              .params(studentId, from, to)
              .query()
              .singleRow());
      out.put(
          "unitTests",
          jdbc.sql(
                  """
                  select u.grade, u.title as unit, sc.score, sc.retest, sc.tested_on, sc.note
                    from student_unit_score sc join curriculum_unit u on u.id = sc.unit_id
                   where sc.student_id = ? and (sc.tested_on between ? and ? or (sc.tested_on is null and sc.retest))
                   order by sc.tested_on nulls last, u.sort_order
                   limit 40
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
      out.put(
          "studyLog",
          jdbc.sql(
                  """
                  select sl.studied_on, u.title as unit, cl.content as lesson, sl.status, w.name as workbook, sl.note
                    from study_log sl
                    join curriculum_lesson cl on cl.id = sl.lesson_id
                    join curriculum_unit u on u.id = cl.unit_id
                    left join workbook w on w.id = sl.workbook_id
                   where sl.student_id = ? and sl.studied_on between ? and ?
                   order by sl.studied_on desc limit 40
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
      out.put(
          "achievementNotes",
          jdbc.sql(
                  """
                  select s.name as subject, n.grade, n.achievement, n.note
                    from student_course_note n join subject s on s.id = n.subject_id
                   where n.student_id = ? order by s.name, n.grade
                  """)
              .param(studentId)
              .query()
              .listOfRows());
    }

    if (granted.contains(Permission.CONSULT_READ)) {
      out.put(
          "consultations",
          jdbc.sql(
                  """
                  select (n.consulted_at at time zone 'Asia/Seoul')::date as date, n.channel,
                         left(n.content, 400) as content, n.next_contact_on
                    from consultation_note n
                   where n.student_id = ? and (n.consulted_at at time zone 'Asia/Seoul')::date between ? and ?
                   order by n.consulted_at desc limit 8
                  """)
              .params(studentId, from, to)
              .query()
              .listOfRows());
    }

    if (granted.contains(Permission.BILLING_READ)) {
      out.put(
          "unpaidInvoices",
          jdbc.sql(
                  """
                  select title, total_amount, paid_amount, due_date, status
                    from invoice where student_id = ? and status in ('UNPAID', 'PARTIAL')
                   order by due_date
                  """)
              .param(studentId)
              .query()
              .listOfRows());
    }
    return out;
  }

  // ---------------------------------------------------------------------
  // 관리가 필요한 학생
  // ---------------------------------------------------------------------
  private List<Map<String, Object>> attendanceAlerts(int days) {
    LocalDate to = LocalDate.now(KST);
    LocalDate from = to.minusDays(days - 1L);
    return jdbc.sql(
            """
            select st.id as student_id, st.name, st.grade,
                   count(*) filter (where a.status = 'ABSENT') as absent,
                   count(*) filter (where a.status = 'LATE') as late,
                   count(*) filter (where a.status = 'EARLY_LEAVE') as early_leave,
                   count(*) filter (where a.status <> 'EXCUSED') as checked,
                   max((l.starts_at at time zone 'Asia/Seoul')::date) filter (where a.status = 'ABSENT') as last_absent
              from attendance a join lesson l on l.id = a.lesson_id join student st on st.id = a.student_id
             where st.status = 'ENROLLED' and (l.starts_at at time zone 'Asia/Seoul')::date between ? and ?
             group by st.id, st.name, st.grade
            having count(*) filter (where a.status in ('ABSENT', 'LATE', 'EARLY_LEAVE')) > 0
             order by 4 desc, 5 desc, 6 desc, st.name
             limit 30
            """)
        .params(from, to)
        .query()
        .listOfRows();
  }

  private List<Map<String, Object>> learningAlerts(int days) {
    LocalDate to = LocalDate.now(KST);
    LocalDate from = to.minusDays(days - 1L);
    return jdbc.sql(
            """
            with ex as (
              select es.student_id, round(avg(100.0 * es.score / nullif(x.max_score, 0)), 1) as exam_avg_pct, count(*) as exams
                from exam_score es join exam x on x.id = es.exam_id
               where es.score is not null and x.exam_date between ? and ?
               group by es.student_id),
            asg as (
              select sb.student_id, count(*) as missed_assignments
                from assignment_submission sb join assignment a on a.id = sb.assignment_id
               where sb.status in ('NOT_SUBMITTED', 'INCOMPLETE') and a.due_at < now()
                 and (a.created_at at time zone 'Asia/Seoul')::date between ? and ?
               group by sb.student_id),
            rt as (
              select student_id, count(*) as retest_units from student_unit_score where retest group by student_id)
            select st.id as student_id, st.name, st.grade, ex.exam_avg_pct, coalesce(ex.exams, 0) as exams,
                   coalesce(asg.missed_assignments, 0) as missed_assignments, coalesce(rt.retest_units, 0) as retest_units
              from student st
              left join ex on ex.student_id = st.id
              left join asg on asg.student_id = st.id
              left join rt on rt.student_id = st.id
             where st.status = 'ENROLLED'
               and (ex.exam_avg_pct < 70 or asg.missed_assignments > 0 or rt.retest_units > 0)
             order by (case when ex.exam_avg_pct < 70 then 1 else 0 end) + coalesce(asg.missed_assignments, 0)
                      + coalesce(rt.retest_units, 0) desc, ex.exam_avg_pct nulls last, st.name
             limit 30
            """)
        .params(from, to, from, to)
        .query()
        .listOfRows();
  }

  private Map<String, Object> unpaidInvoices() {
    LocalDate today = LocalDate.now(KST);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(
        "total",
        jdbc.sql(
                """
                select count(*) as invoices, count(distinct student_id) as students,
                       coalesce(sum(total_amount - paid_amount), 0) as amount,
                       coalesce(sum(total_amount - paid_amount) filter (where due_date < ?), 0) as overdue_amount
                  from invoice where status in ('UNPAID', 'PARTIAL')
                """)
            .param(today)
            .query()
            .singleRow());
    out.put(
        "byStudent",
        jdbc.sql(
                """
                select st.id as student_id, st.name, st.grade, st.status as student_status, count(*) as invoices,
                       sum(i.total_amount - i.paid_amount) as amount, min(i.due_date) as oldest_due,
                       bool_or(i.due_date < ?) as overdue
                  from invoice i join student st on st.id = i.student_id
                 where i.status in ('UNPAID', 'PARTIAL')
                 group by st.id, st.name, st.grade, st.status
                 order by 6 desc limit 30
                """)
            .param(today)
            .query()
            .listOfRows());
    return out;
  }

  // ---------------------------------------------------------------------
  private List<Map<String, Object>> rows(String sql) {
    return jdbc.sql(sql).query().listOfRows();
  }

  /** from~to 인자 (기본: 오늘까지 최근 defaultDays일, 최대 1년) */
  private static LocalDate[] range(JsonNode args, int defaultDays) {
    LocalDate today = LocalDate.now(KST);
    LocalDate to = date(args, "to", today);
    LocalDate from = date(args, "from", to.minusDays(defaultDays - 1L));
    if (from.isAfter(to)) {
      throw invalid("from이 to보다 늦습니다.");
    }
    if (from.plusDays(MAX_DAYS).isBefore(to)) {
      from = to.minusDays(MAX_DAYS);
    }
    return new LocalDate[] {from, to};
  }

  private static LocalDate date(JsonNode args, String field, LocalDate fallback) {
    String value = text(args, field);
    if (value == null) {
      return fallback;
    }
    try {
      return LocalDate.parse(value.length() > 10 ? value.substring(0, 10) : value);
    } catch (DateTimeParseException ex) {
      throw invalid(field + "는 YYYY-MM-DD 형식이어야 합니다: " + value);
    }
  }

  private static String text(JsonNode args, String field) {
    if (args == null || !args.hasNonNull(field)) {
      return null;
    }
    String value = args.get(field).asString("").strip();
    return value.isEmpty() ? null : value;
  }

  private static int intArg(JsonNode args, String field, int fallback, int min, int max) {
    if (args == null || !args.hasNonNull(field)) {
      return fallback;
    }
    int value = args.get(field).asInt(fallback);
    return Math.max(min, Math.min(max, value));
  }

  private static long num(Map<String, Object> row, String key) {
    return row.get(key) instanceof Number n ? n.longValue() : 0;
  }

  private static double pct(long part, long whole) {
    return Math.round(1000.0 * part / whole) / 10.0;
  }

  private static BusinessException invalid(String message) {
    return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
  }
}
