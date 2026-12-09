package com.sigma.settings;

import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.Permission;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 통계·리포트 (FR-AC-090~092). 최근 12개월 재원생·매출, 이번 달 청구·수납, 학년·반·강사·상담 유입 경로별 현황.
 *
 * <p>매출은 청구서(invoice)·수납(tuition_payment) 기준이라 청구 기능을 쓰기 전에는 0으로 나온다.
 */
@RestController
class ReportController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final List<String> GRADES =
      List.of("초4", "초5", "초6", "중1", "중2", "중3", "고1", "고2", "고3");

  record GradeCount(String grade, int count) {}

  record Reason(String reason, int count) {}

  record TeacherLoad(String name, String subject, int students, int classes) {}

  record Method(String method, long amount) {}

  record LeadSource(String source, int total, int converted) {}

  record ClassAttendance(String name, double rate, double fill, String subject) {}

  record Reports(
      List<MonthlySeries.MonthlySales> monthlySales,
      List<MonthlySeries.MonthlyStudents> monthlyStudents,
      long billed,
      long paid,
      long discount,
      List<GradeCount> byGrade,
      List<Reason> withdrawReasons,
      List<TeacherLoad> teacherLoad,
      List<Method> paymentMethods,
      List<LeadSource> leadSources,
      List<ClassAttendance> classAttendance,
      int multiClassStudents) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final MonthlySeries series;

  ReportController(DataSource dataSource, AccessGuard guard, MonthlySeries series) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.series = series;
  }

  @GetMapping("/api/v1/academy/reports")
  @Transactional(readOnly = true)
  Reports reports() {
    guard.read(Permission.REPORT_OPERATION);
    YearMonth now = YearMonth.now(KST);
    List<MonthlySeries.MonthlySales> sales = series.sales(12);
    List<MonthlySeries.MonthlyStudents> students = series.students(12);
    MonthlySeries.MonthlySales current = sales.getLast();
    long discount =
        jdbc.sql(
                "select coalesce(sum(discount_amount), 0) from invoice where status <> 'CANCELED' and billing_month = ?")
            .param(now.atDay(1))
            .query(Long.class)
            .single();

    List<GradeCount> byGrade = new ArrayList<>();
    Map<String, Integer> gradeCounts = new java.util.HashMap<>();
    jdbc.sql(
            "select grade, count(*) as n from student where status = 'ENROLLED' and grade is not null group by grade")
        .query()
        .listOfRows()
        .forEach(
            row -> gradeCounts.put((String) row.get("grade"), ((Number) row.get("n")).intValue()));
    for (String g : GRADES) {
      if (gradeCounts.containsKey(g)) {
        byGrade.add(new GradeCount(g, gradeCounts.get(g)));
      }
    }

    List<Reason> reasons =
        jdbc.sql(
                """
                select coalesce(nullif(withdraw_reason, ''), '기타') as reason, count(*) as n from student
                 where status = 'WITHDRAWN' group by 1 order by 2 desc
                """)
            .query((rs, i) -> new Reason(rs.getString("reason"), rs.getInt("n")))
            .list();
    List<TeacherLoad> teachers =
        jdbc.sql(
                """
                select m.display_name, coalesce(m.subject, '') as subject,
                       (select count(*) from class_group cg where cg.teacher_member_id = m.id and cg.status = 'ACTIVE') as classes,
                       (select count(*) from enrollment e join class_group cg on cg.id = e.class_group_id
                         where cg.teacher_member_id = m.id and cg.status = 'ACTIVE' and e.end_date is null) as students
                  from tenant_member m join tenant_role r on r.id = m.role_id
                 where m.status = 'ACTIVE' and r.code = 'TEACHER' order by m.display_name
                """)
            .query(
                (rs, i) ->
                    new TeacherLoad(
                        rs.getString("display_name"),
                        rs.getString("subject"),
                        rs.getInt("students"),
                        rs.getInt("classes")))
            .list();
    List<Method> methods =
        jdbc.sql(
                """
                select method, sum(amount) as amount from tuition_payment
                 where status in ('PAID', 'PARTIALLY_REFUNDED') and (paid_at at time zone 'Asia/Seoul')::date >= ?
                 group by method order by 2 desc
                """)
            .param(now.atDay(1))
            .query((rs, i) -> new Method(rs.getString("method"), rs.getLong("amount")))
            .list();
    List<LeadSource> leads =
        jdbc.sql(
                """
                select coalesce(nullif(source, ''), '기타') as source, count(*) as total,
                       count(*) filter (where status = 'CONVERTED') as converted
                  from consultation_lead group by 1 order by 2 desc
                """)
            .query(
                (rs, i) ->
                    new LeadSource(
                        rs.getString("source"), rs.getInt("total"), rs.getInt("converted")))
            .list();
    List<ClassAttendance> classes =
        jdbc.sql(
                """
                select cg.name, s.name as subject, coalesce(cg.capacity, 0) as capacity,
                       (select count(*) from enrollment e where e.class_group_id = cg.id and e.end_date is null) as enrolled,
                       (select count(*) from attendance a join lesson l on l.id = a.lesson_id where l.class_group_id = cg.id) as checked,
                       (select count(*) from attendance a join lesson l on l.id = a.lesson_id
                         where l.class_group_id = cg.id and a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) as attended
                  from class_group cg join course c on c.id = cg.course_id join subject s on s.id = c.subject_id
                 where cg.status = 'ACTIVE' order by cg.name
                """)
            .query(
                (rs, i) -> {
                  int checked = rs.getInt("checked");
                  int capacity = rs.getInt("capacity");
                  return new ClassAttendance(
                      rs.getString("name"),
                      checked == 0
                          ? 0
                          : Math.round(1000.0 * rs.getInt("attended") / checked) / 10.0,
                      capacity == 0
                          ? 0
                          : Math.round(1000.0 * rs.getInt("enrolled") / capacity) / 10.0,
                      rs.getString("subject"));
                })
            .list();
    int multi =
        jdbc.sql(
                """
                select count(*) from (select e.student_id from enrollment e join student st on st.id = e.student_id
                                       where e.end_date is null and st.status = 'ENROLLED'
                                       group by e.student_id having count(*) >= 2) x
                """)
            .query(Integer.class)
            .single();
    return new Reports(
        sales,
        students,
        current.billed(),
        current.paid(),
        discount,
        byGrade,
        reasons,
        teachers,
        methods,
        leads,
        classes,
        multi);
  }
}
