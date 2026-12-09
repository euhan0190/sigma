package com.sigma.settings;

import com.sigma.lesson.LessonQueries;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.Permission;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 대시보드 지표 (FR-AC-001): 재원생, 오늘 수업·출결, 이번 달 청구·수납, 미납, 상담 예약, 반 충원율, 과목별 매출, 최근 활동, 메시지 포인트.
 *
 * <p>출석률 = (출석 + 지각 + 조퇴) / 체크한 출결. 오늘 출결은 시작한 수업만 센다.
 */
@RestController
class DashboardController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  record Breakdown(int PRESENT, int LATE, int ABSENT, int EXCUSED, int EARLY_LEAVE, int UNCHECKED) {

    double rate() {
      int checked = PRESENT + LATE + ABSENT + EXCUSED + EARLY_LEAVE;
      return checked == 0
          ? 0
          : Math.round(1000.0 * (PRESENT + LATE + EARLY_LEAVE) / checked) / 10.0;
    }
  }

  record Consult(
      UUID id,
      String studentName,
      String guardianName,
      String phone,
      String school,
      String grade,
      String interest,
      String source,
      String status,
      Instant scheduledAt,
      UUID assigneeId,
      String assignee,
      Instant createdAt,
      String memo) {}

  record Unpaid(
      UUID studentId, String name, String grade, long amount, int days, boolean reminded) {}

  record ClassFill(UUID id, String name, int enrolled, int capacity, double rate, String subject) {}

  record SubjectRevenue(String subject, long amount) {}

  record Activity(String id, String kind, String text, Instant at) {}

  record Dashboard(
      int enrolled,
      int enrolledDelta,
      List<Integer> enrolledTrend,
      Breakdown attendanceToday,
      double attendanceRateToday,
      List<Double> attendanceRateTrend,
      long billedThisMonth,
      long paidThisMonth,
      double collectionRate,
      List<Double> collectionTrend,
      long unpaidAmount,
      int unpaidCount,
      int overdueLongCount,
      List<MonthlySeries.MonthlySales> monthlySales,
      List<MonthlySeries.MonthlyStudents> monthlyStudents,
      List<LessonQueries.LessonView> todayLessons,
      List<Consult> upcomingConsults,
      List<Unpaid> topUnpaid,
      List<ClassFill> classFill,
      List<SubjectRevenue> subjectRevenue,
      List<Activity> activities,
      long messagePoints) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final LessonQueries lessons;
  private final MonthlySeries series;
  private final PiiCipher cipher;

  DashboardController(
      DataSource dataSource,
      AccessGuard guard,
      LessonQueries lessons,
      MonthlySeries series,
      PiiCipher cipher) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.lessons = lessons;
    this.series = series;
    this.cipher = cipher;
  }

  @GetMapping("/api/v1/academy/dashboard")
  @Transactional
  Dashboard dashboard() {
    guard.read(Permission.DASHBOARD_READ);
    LocalDate today = LocalDate.now(KST);
    int enrolled =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Integer.class)
            .single();
    List<MonthlySeries.MonthlyStudents> students = series.students(12);
    List<MonthlySeries.MonthlySales> sales = series.sales(12);
    MonthlySeries.MonthlyStudents thisMonth = students.getLast();

    // 오늘 수업·출결 (시작한 수업만)
    List<LessonQueries.LessonView> todays = lessons.between(today, today);
    Set<UUID> started =
        todays.stream()
            .filter(l -> "DONE".equals(l.state()) || "ONGOING".equals(l.state()))
            .map(LessonQueries.LessonView::id)
            .collect(Collectors.toSet());
    int expected =
        todays.stream()
            .filter(l -> started.contains(l.id()))
            .mapToInt(LessonQueries.LessonView::enrolled)
            .sum();
    Breakdown attendanceToday = breakdown(started, expected);

    // 최근 7 수업일 출석률
    List<Double> attendanceTrend =
        jdbc.sql(
                """
                select d, case when n = 0 then 0 else round(1000.0 * ok / n) / 10.0 end as rate from (
                  select (l.starts_at at time zone 'Asia/Seoul')::date as d, count(a.id) as n,
                         count(a.id) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) as ok
                    from lesson l join attendance a on a.lesson_id = l.id
                   where l.starts_at < ? and l.status <> 'CANCELED'
                   group by 1 order by 1 desc limit 7) x order by d
                """)
            .param(today.atStartOfDay(KST).toOffsetDateTime())
            .query((rs, i) -> rs.getDouble("rate"))
            .list();

    // 이번 달 청구·수납, 미납
    LocalDate monthStart = YearMonth.now(KST).atDay(1);
    Map<String, Object> month =
        jdbc.sql(
                "select coalesce(sum(total_amount), 0) as billed, coalesce(sum(paid_amount), 0) as paid from invoice where status <> 'CANCELED' and billing_month = ?")
            .param(monthStart)
            .query()
            .singleRow();
    long billed = ((Number) month.get("billed")).longValue();
    long paid = ((Number) month.get("paid")).longValue();
    List<Unpaid> unpaid =
        jdbc.sql(
                """
                select s.id, s.name, s.grade, sum(i.total_amount - i.paid_amount) as amount,
                       greatest(0, ? - min(i.due_date)) as days, bool_or(i.last_reminded_at is not null) as reminded
                  from invoice i join student s on s.id = i.student_id
                 where i.status in ('UNPAID', 'PARTIAL')
                 group by s.id, s.name, s.grade
                 order by days desc, amount desc
                """)
            .param(today)
            .query(
                (rs, i) ->
                    new Unpaid(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("grade") == null ? "" : rs.getString("grade"),
                        rs.getLong("amount"),
                        rs.getInt("days"),
                        rs.getBoolean("reminded")))
            .list();

    List<Consult> consults =
        jdbc.sql(
                """
                select l.*, m.display_name as assignee_name from consultation_lead l
                  left join tenant_member m on m.id = l.assignee_member_id
                 where l.status = 'SCHEDULED' and l.scheduled_at > now() order by l.scheduled_at limit 5
                """)
            .query(
                (rs, i) ->
                    new Consult(
                        rs.getObject("id", UUID.class),
                        rs.getString("student_name"),
                        nz(rs.getString("guardian_name")),
                        Masking.phone(cipher.decrypt(rs.getBytes("phone_enc"))),
                        nz(rs.getString("school_name")),
                        nz(rs.getString("grade")),
                        nz(rs.getString("interest")),
                        nz(rs.getString("source")),
                        rs.getString("status"),
                        instant(rs.getTimestamp("scheduled_at")),
                        rs.getObject("assignee_member_id", UUID.class),
                        rs.getString("assignee_name") == null ? "-" : rs.getString("assignee_name"),
                        instant(rs.getTimestamp("created_at")),
                        nz(rs.getString("memo"))))
            .list();

    List<ClassFill> classFill =
        jdbc
            .sql(
                """
                select cg.id, cg.name, coalesce(cg.capacity, 0) as capacity, s.name as subject,
                       (select count(*) from enrollment e join student st on st.id = e.student_id
                         where e.class_group_id = cg.id and e.end_date is null and st.status = 'ENROLLED') as enrolled
                  from class_group cg join course c on c.id = cg.course_id join subject s on s.id = c.subject_id
                 where cg.status = 'ACTIVE'
                """)
            .query(
                (rs, i) -> {
                  int cap = rs.getInt("capacity");
                  int n = rs.getInt("enrolled");
                  return new ClassFill(
                      rs.getObject("id", UUID.class),
                      rs.getString("name"),
                      n,
                      cap,
                      cap == 0 ? 0 : Math.round(1000.0 * n / cap) / 10.0,
                      rs.getString("subject"));
                })
            .list()
            .stream()
            .sorted((a, b) -> Double.compare(b.rate(), a.rate()))
            .toList();

    List<SubjectRevenue> revenue =
        jdbc.sql(
                """
                select s.name, coalesce(sum(it.amount) filter (where i.id is not null), 0) as amount
                  from subject s
                  left join course c on c.subject_id = s.id
                  left join class_group cg on cg.course_id = c.id
                  left join invoice_item it on it.class_group_id = cg.id
                  left join invoice i on i.id = it.invoice_id and i.status <> 'CANCELED' and i.billing_month = ?
                 group by s.name, s.sort_order order by s.sort_order, s.name
                """)
            .param(monthStart)
            .query((rs, i) -> new SubjectRevenue(rs.getString("name"), rs.getLong("amount")))
            .list();

    long points =
        jdbc.sql(
                "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
            .query(Long.class)
            .single();

    List<Double> collectionTrend =
        sales.subList(sales.size() - 6, sales.size()).stream()
            .map(m -> m.billed() == 0 ? 0.0 : Math.round(1000.0 * m.paid() / m.billed()) / 10.0)
            .toList();

    return new Dashboard(
        enrolled,
        thisMonth.joined() - thisMonth.left(),
        students.stream().map(MonthlySeries.MonthlyStudents::enrolled).toList(),
        attendanceToday,
        attendanceToday.rate(),
        attendanceTrend,
        billed,
        paid,
        billed == 0 ? 0 : Math.round(1000.0 * paid / billed) / 10.0,
        collectionTrend,
        unpaid.stream().mapToLong(Unpaid::amount).sum(),
        unpaid.size(),
        (int) unpaid.stream().filter(u -> u.days() >= 30).count(),
        sales,
        students,
        todays,
        consults,
        unpaid.stream().limit(6).toList(),
        classFill,
        revenue,
        activities(),
        points);
  }

  private Breakdown breakdown(Set<UUID> lessonIds, int expected) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    if (!lessonIds.isEmpty()) {
      jdbc.sql(
              "select status, count(*) as n from attendance where lesson_id = any(?) group by status")
          .param(lessonIds.toArray(new UUID[0]))
          .query()
          .listOfRows()
          .forEach(
              row -> counts.put((String) row.get("status"), ((Number) row.get("n")).intValue()));
    }
    int checked = counts.values().stream().mapToInt(Integer::intValue).sum();
    return new Breakdown(
        counts.getOrDefault("PRESENT", 0),
        counts.getOrDefault("LATE", 0),
        counts.getOrDefault("ABSENT", 0),
        counts.getOrDefault("EXCUSED", 0),
        counts.getOrDefault("EARLY_LEAVE", 0),
        Math.max(0, expected - checked));
  }

  /** 최근 활동 8건: 수납, 학생 등록, 상담 문의, 결석, 메시지 발송 */
  private List<Activity> activities() {
    List<Activity> out = new ArrayList<>();
    jdbc.sql(
            """
            (select 'PAYMENT' as kind, p.id::text as id, coalesce(s.name, '(삭제된 학생)') || ' 학생 수강료 ' || to_char(p.amount, 'FM999,999,999,990') || '원 수납' as text, coalesce(p.paid_at, p.created_at) as at
               from tuition_payment p join invoice i on i.id = p.invoice_id left join student s on s.id = i.student_id
              where p.status = 'PAID' order by 4 desc limit 8)
            union all
            (select 'STUDENT', s.id::text, s.name || ' 학생 등록 (' || coalesce(s.grade, '') || ')', s.created_at
               from student s order by s.created_at desc limit 8)
            union all
            (select 'CONSULT', l.id::text, l.student_name || ' 상담 문의 등록' || coalesce(' · ' || l.interest, ''), l.created_at
               from consultation_lead l order by l.created_at desc limit 8)
            union all
            (select 'ATTENDANCE', a.id::text, s.name || ' 학생 결석 · ' || coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), a.checked_at
               from attendance a join student s on s.id = a.student_id join lesson l on l.id = a.lesson_id
               left join class_group cg on cg.id = l.class_group_id
              where a.status = 'ABSENT' order by a.checked_at desc limit 8)
            union all
            (select 'MESSAGE', m.id::text, coalesce(nullif(m.title, ''), '메시지') || ' 발송 ' || m.total_count || '건', m.created_at
               from message_send m order by m.created_at desc limit 8)
            order by at desc limit 8
            """)
        .query()
        .listOfRows()
        .forEach(
            row -> {
              String text = (String) row.get("text");
              out.add(
                  new Activity(
                      (String) row.get("kind") + "-" + row.get("id"),
                      (String) row.get("kind"),
                      text,
                      instant(row.get("at"))));
            });
    return out;
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
