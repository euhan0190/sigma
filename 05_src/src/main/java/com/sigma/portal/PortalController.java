package com.sigma.portal;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학부모 포털 조회 API. 응답 모양은 화면(api/portal.ts)의 예시 데이터와 같다.
 *
 * <p>보호자(GUARDIAN)·학생 계정은 자기 자녀만 본다. 학원 직원은 '학부모 화면 미리보기'로 학생을 지정해(studentId) 그 학생 보호자가 보는 화면을 읽기
 * 전용으로 볼 수 있다(STUDENT_READ 필요).
 */
@RestController
@RequestMapping("/api/v1/portal")
class PortalController {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  record Me(String guardianName, String academyName) {}

  record Child(UUID id, String name, String grade, String school, List<String> classes) {}

  record LessonView(
      UUID id,
      String className,
      String date,
      String startTime,
      String endTime,
      String room,
      String teacher,
      String state) {}

  record Unpaid(UUID id, String title, long amount, LocalDate dueDate) {}

  record NoticeRef(UUID id, String title, Instant publishedAt, boolean pinned) {}

  record AssignmentRef(UUID id, String title, Instant dueAt, String className) {}

  record Home(
      List<LessonView> todayLessons,
      LessonView nextLesson,
      List<Unpaid> unpaid,
      double attendanceRate,
      List<NoticeRef> notices,
      List<AssignmentRef> assignments) {}

  record Slot(
      int dayOfWeek,
      String startTime,
      String endTime,
      String className,
      String teacher,
      String room) {}

  record AttendanceRow(String date, String time, String className, String status) {}

  record InvoiceItem(String description, long amount, long discount) {}

  record Invoice(
      UUID id,
      String invoiceNo,
      String title,
      String billingMonth,
      long gross,
      long discount,
      long total,
      long paid,
      String status,
      LocalDate dueDate,
      List<InvoiceItem> items) {}

  record Notice(
      UUID id, String title, String content, boolean pinned, Instant publishedAt, String author) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  PortalController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping("/me")
  @Transactional(readOnly = true)
  Me me(@RequestParam(required = false) UUID studentId) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    String name;
    if (staff(user)) {
      requireChild(user, requirePreview(studentId));
      name =
          jdbc.sql(
                  """
                  select g.name from student_guardian sg join guardian g on g.id = sg.guardian_id
                   where sg.student_id = ? order by sg.is_primary desc limit 1
                  """)
              .param(studentId)
              .query(String.class)
              .optional()
              .orElse("보호자");
    } else {
      name =
          jdbc.sql("select name from guardian where user_id = ? order by created_at limit 1")
              .param(user.userId())
              .query(String.class)
              .optional()
              .orElse("보호자");
    }
    String academy =
        jdbc.sql("select name from tenant where id = ?")
            .param(user.tenantId())
            .query(String.class)
            .single();
    return new Me(name, academy);
  }

  @GetMapping("/children")
  @Transactional(readOnly = true)
  List<Child> children(@RequestParam(required = false) UUID studentId) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    boolean preview = staff(user);
    if (preview) {
      requireChild(user, requirePreview(studentId));
    }
    return jdbc.sql(
            """
            select distinct s.id, s.name, s.grade, s.school_name,
                   coalesce((select array_agg(cg.name order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                              where e.student_id = s.id and e.end_date is null), '{}') as classes
              from student s
              left join student_guardian sg on sg.student_id = s.id
              left join guardian g on g.id = sg.guardian_id
             where s.status <> 'WITHDRAWN' and (case when ? then s.id = ? else g.user_id = ? end)
             order by s.name
            """)
        .params(preview, studentId, user.userId())
        .query(
            (rs, i) ->
                new Child(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    List.of((String[]) rs.getArray(5).getArray())))
        .list();
  }

  @GetMapping("/children/{id}/home")
  @Transactional(readOnly = true)
  Home home(@PathVariable UUID id) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    requireChild(user, id);
    LocalDate today = LocalDate.now(KST);
    Timestamp dayStart = Timestamp.from(today.atStartOfDay(KST).toInstant());
    Timestamp dayEnd = Timestamp.from(today.plusDays(1).atStartOfDay(KST).toInstant());
    List<LessonView> todayLessons =
        lessons(id, "l.starts_at >= ? and l.starts_at < ?", List.of(dayStart, dayEnd), 20);
    List<LessonView> next =
        lessons(id, "l.starts_at >= ? and l.status <> 'CANCELED'", List.of(dayEnd), 1);
    List<Unpaid> unpaid =
        jdbc.sql(
                """
                select id, title, total_amount - paid_amount, due_date from invoice
                 where student_id = ? and status in ('UNPAID','PARTIAL') order by due_date
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new Unpaid(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getLong(3),
                        rs.getObject(4, LocalDate.class)))
            .list();
    double rate =
        jdbc.sql(
                """
                select coalesce(100.0 * count(*) filter (where status in ('PRESENT','LATE','EARLY_LEAVE'))
                                / nullif(count(*), 0), 100)
                  from attendance where student_id = ?
                """)
            .param(id)
            .query(Double.class)
            .single();
    List<NoticeRef> notices =
        notices(user, id).stream()
            .limit(3)
            .map(n -> new NoticeRef(n.id(), n.title(), n.publishedAt(), n.pinned()))
            .toList();
    List<AssignmentRef> assignments =
        jdbc.sql(
                """
                select a.id, a.title, a.due_at, coalesce(cg.name, '개별 과제') from assignment a
                  join assignment_submission s on s.assignment_id = a.id and s.student_id = ?
                  left join class_group cg on cg.id = a.class_group_id
                 where a.due_at >= now() order by a.due_at limit 10
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new AssignmentRef(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getTimestamp(3).toInstant(),
                        rs.getString(4)))
            .list();
    return new Home(
        todayLessons, next.isEmpty() ? null : next.getFirst(), unpaid, rate, notices, assignments);
  }

  @GetMapping("/children/{id}/timetable")
  @Transactional(readOnly = true)
  List<Slot> timetable(@PathVariable UUID id) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    requireChild(user, id);
    return jdbc.sql(
            """
            select cs.day_of_week, to_char(cs.start_time, 'HH24:MI'), to_char(cs.end_time, 'HH24:MI'),
                   cg.name, m.display_name, r.name
              from enrollment e
              join class_group cg on cg.id = e.class_group_id
              join class_schedule cs on cs.class_group_id = cg.id and cs.valid_to is null
              left join tenant_member m on m.id = cg.teacher_member_id
              left join classroom r on r.id = cs.classroom_id
             where e.student_id = ? and e.end_date is null
            union all
            select ss.day_of_week, to_char(ss.start_time, 'HH24:MI'), to_char(ss.end_time, 'HH24:MI'),
                   case ss.kind when 'CLINIC' then '클리닉' else '본수업' end, null, null
              from student_schedule ss
             where ss.student_id = ? and ss.valid_from <= current_date and (ss.valid_to is null or ss.valid_to >= current_date)
             order by 1, 2
            """)
        .params(id, id)
        .query(
            (rs, i) ->
                new Slot(
                    rs.getInt(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6)))
        .list();
  }

  @GetMapping("/children/{id}/attendance")
  @Transactional(readOnly = true)
  List<AttendanceRow> attendance(@PathVariable UUID id) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    requireChild(user, id);
    return jdbc.sql(
            """
            select to_char(l.starts_at at time zone 'Asia/Seoul', 'YYYY-MM-DD'),
                   to_char(l.starts_at at time zone 'Asia/Seoul', 'HH24:MI') || '-' || to_char(l.ends_at at time zone 'Asia/Seoul', 'HH24:MI'),
                   coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), a.status
              from attendance a join lesson l on l.id = a.lesson_id left join class_group cg on cg.id = l.class_group_id
             where a.student_id = ?
             order by l.starts_at desc
             limit 300
            """)
        .param(id)
        .query(
            (rs, i) ->
                new AttendanceRow(
                    rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
        .list();
  }

  @GetMapping("/children/{id}/invoices")
  @Transactional(readOnly = true)
  List<Invoice> invoices(@PathVariable UUID id) {
    CurrentUser user = viewer(Permission.PORTAL_PAY);
    requireChild(user, id);
    Map<UUID, List<InvoiceItem>> items = new LinkedHashMap<>();
    jdbc.sql(
            """
            select it.invoice_id, it.description, it.unit_price * it.quantity, it.discount_amount
              from invoice_item it join invoice i on i.id = it.invoice_id
             where i.student_id = ? and i.status <> 'CANCELED'
             order by it.id
            """)
        .param(id)
        .query(
            (RowCallbackHandler)
                rs ->
                    items
                        .computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                        .add(new InvoiceItem(rs.getString(2), rs.getLong(3), rs.getLong(4))));
    return jdbc.sql(
            """
            select id, invoice_no, title, billing_month, gross_amount, discount_amount, total_amount, paid_amount, status, due_date
              from invoice where student_id = ? and status <> 'CANCELED'
             order by coalesce(billing_month, issued_at::date) desc, invoice_no desc
            """)
        .param(id)
        .query(
            (rs, i) -> {
              UUID invoiceId = rs.getObject(1, UUID.class);
              LocalDate bm = rs.getObject(4, LocalDate.class);
              return new Invoice(
                  invoiceId,
                  rs.getString(2),
                  rs.getString(3),
                  bm == null ? null : YearMonth.from(bm).toString(),
                  rs.getLong(5),
                  rs.getLong(6),
                  rs.getLong(7),
                  rs.getLong(8),
                  rs.getString(9),
                  rs.getObject(10, LocalDate.class),
                  items.getOrDefault(invoiceId, List.of()));
            })
        .list();
  }

  /** 전체 공지와, 자녀가 수강 중인 반 대상 공지 (게시된 것만) */
  @GetMapping("/notices")
  @Transactional(readOnly = true)
  List<Notice> notices(@RequestParam(required = false) UUID studentId) {
    CurrentUser user = viewer(Permission.PORTAL_READ);
    if (staff(user)) {
      requireChild(user, requirePreview(studentId));
    }
    return notices(user, studentId);
  }

  /** 보호자는 모든 자녀의 반 대상 공지, 직원 미리보기는 지정한 학생의 반 대상 공지 */
  private List<Notice> notices(CurrentUser user, UUID studentId) {
    boolean preview = staff(user);
    return jdbc.sql(
            """
            select n.id, n.title, n.content, n.is_pinned, coalesce(n.published_at, n.created_at), m.display_name
              from notice n left join tenant_member m on m.id = n.author_id
             where coalesce(n.published_at, n.created_at) <= now()
               and (n.target_type = 'ALL' or exists (
                     select 1 from notice_target nt
                       join enrollment e on e.class_group_id = nt.class_group_id and e.end_date is null
                       left join student_guardian sg on sg.student_id = e.student_id
                       left join guardian g on g.id = sg.guardian_id
                      where nt.notice_id = n.id and (case when ? then e.student_id = ? else g.user_id = ? end)))
             order by n.is_pinned desc, coalesce(n.published_at, n.created_at) desc
             limit 100
            """)
        .params(preview, studentId, user.userId())
        .query(
            (rs, i) ->
                new Notice(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getBoolean(4),
                    rs.getTimestamp(5).toInstant(),
                    rs.getString(6)))
        .list();
  }

  private List<LessonView> lessons(UUID studentId, String where, List<Object> params, int limit) {
    List<Object> all = new ArrayList<>();
    all.add(studentId);
    all.addAll(params);
    Instant now = Instant.now();
    return jdbc.sql(
            """
            select l.id, coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), l.starts_at, l.ends_at, r.name, m.display_name, l.status
              from lesson l
              join lesson_roster lr on lr.lesson_id = l.id and lr.student_id = ?
              left join class_group cg on cg.id = l.class_group_id
              left join classroom r on r.id = l.classroom_id
              left join tenant_member m on m.id = coalesce(l.teacher_member_id, cg.teacher_member_id)
             where %s
             order by l.starts_at
             limit %d
            """
                .formatted(where, limit))
        .params(all)
        .query(
            (rs, i) -> {
              ZonedDateTime start = rs.getTimestamp(3).toInstant().atZone(KST);
              ZonedDateTime end = rs.getTimestamp(4).toInstant().atZone(KST);
              String state =
                  "CANCELED".equals(rs.getString(7))
                      ? "CANCELED"
                      : end.toInstant().isBefore(now)
                          ? "DONE"
                          : start.toInstant().isAfter(now) ? "UPCOMING" : "ONGOING";
              return new LessonView(
                  rs.getObject(1, UUID.class),
                  rs.getString(2),
                  start.toLocalDate().toString(),
                  "%02d:%02d".formatted(start.getHour(), start.getMinute()),
                  "%02d:%02d".formatted(end.getHour(), end.getMinute()),
                  rs.getString(5),
                  rs.getString(6),
                  state);
            })
        .list();
  }

  /** 보호자·학생은 포털 권한, 학원 직원(미리보기)은 학생 조회 권한으로 확인한다 */
  private CurrentUser viewer(Permission portalPermission) {
    return staff(CurrentUser.require())
        ? guard.read(Permission.STUDENT_READ)
        : guard.read(portalPermission);
  }

  /** 보호자·학생 계정이 아니면 학원 직원의 미리보기다 */
  private static boolean staff(CurrentUser user) {
    return !"GUARDIAN".equals(user.roleCode()) && !"STUDENT".equals(user.roleCode());
  }

  private static UUID requirePreview(UUID studentId) {
    if (studentId == null) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "학부모 화면 미리보기는 학생을 지정해야 합니다 (studentId).");
    }
    return studentId;
  }

  /** 로그인한 보호자의 자녀인지 확인한다. 아니면(다른 집 자녀 포함) 404. 직원 미리보기는 학생 조회 권한과 학원 학생인지(RLS)만 확인한다. */
  private void requireChild(CurrentUser user, UUID studentId) {
    if (staff(user)) {
      boolean exists =
          jdbc.sql("select exists (select 1 from student where id = ?)")
              .param(studentId)
              .query(Boolean.class)
              .single();
      if (!exists) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
      }
      return;
    }
    boolean mine =
        jdbc.sql(
                """
                select exists (select 1 from guardian g join student_guardian sg on sg.guardian_id = g.id
                                 join student s on s.id = sg.student_id
                                where g.user_id = ? and sg.student_id = ? and s.status <> 'WITHDRAWN')
                """)
            .params(user.userId(), studentId)
            .query(Boolean.class)
            .single();
    if (!mine) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "자녀 정보를 찾을 수 없습니다.");
    }
  }
}
