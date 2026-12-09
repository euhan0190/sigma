package com.sigma.lesson;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.Permission;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 출결현황(학생) (출결 관리 > 출결현황(학생)) — 기간(from~to) 동안 한 학생이 수업을 몇 회 받았는지 본다.
 *
 * <ul>
 *   <li>기본 스케줄: 기간과 겹치는 수강(반 배정)과 그 반의 주간 시간표
 *   <li>수업 회차: 그날 수강 중이던 반의 회차 + 출결이 기록된 회차(보강 등). 받은 수업 = 출석 + 지각 + 조퇴
 *   <li>등하원 기록: 수업이 없는 날의 기록도 함께 보여 준다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class StudentLessonReportController {

  private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
  static final int MAX_DAYS = 366;

  record StudentInfo(UUID id, String studentNo, String name, String grade, String status) {}

  record Slot(int dayOfWeek, String startTime, String endTime, String room) {}

  record Schedule(
      UUID classGroupId,
      String className,
      String subject,
      String teacher,
      LocalDate startDate,
      LocalDate endDate,
      List<Slot> slots) {}

  /**
   * @param state DONE / ONGOING / UPCOMING / CANCELED
   * @param attendance PRESENT / LATE / ABSENT / EARLY_LEAVE / EXCUSED, 체크 안 했으면 null
   */
  record LessonRow(
      UUID lessonId,
      String className,
      String subject,
      String startTime,
      String endTime,
      String type,
      String state,
      String attendance,
      String memo) {}

  record CheckinRow(UUID id, String direction, String method, Instant checkedAt) {}

  record Day(LocalDate date, List<LessonRow> lessons, List<CheckinRow> checkins) {}

  /**
   * @param scheduled 휴강을 뺀 회차
   * @param attended 받은 수업 (출석 + 지각 + 조퇴)
   * @param unchecked 끝났지만 출결을 체크하지 않은 회차
   * @param upcoming 아직 끝나지 않은 회차
   * @param checkinDays 등원 기록이 있는 날
   * @param offScheduleDays 수업 없이 등원한 날
   */
  record Summary(
      int scheduled,
      int attended,
      int present,
      int late,
      int earlyLeave,
      int absent,
      int excused,
      int unchecked,
      int upcoming,
      int canceled,
      int checkinDays,
      int offScheduleDays,
      double rate) {}

  record Report(
      StudentInfo student,
      LocalDate from,
      LocalDate to,
      List<Schedule> schedules,
      Summary summary,
      List<Day> days) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final LessonCalendar calendar;

  StudentLessonReportController(DataSource dataSource, AccessGuard guard, LessonCalendar calendar) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.calendar = calendar;
  }

  @GetMapping("/attendance/students/{studentId}")
  @Transactional // 기간의 정규 회차를 만든다
  Report report(
      @PathVariable UUID studentId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
    guard.read(Permission.ATTENDANCE_READ);
    if (to.isBefore(from) || to.isAfter(from.plusDays(MAX_DAYS - 1))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "기간은 시작일부터 최대 1년까지 조회할 수 있습니다.");
    }
    StudentInfo student =
        jdbc.sql("select id, student_no, name, grade, status from student where id = ?")
            .param(studentId)
            .query(
                (rs, i) ->
                    new StudentInfo(
                        rs.getObject("id", UUID.class),
                        rs.getString("student_no"),
                        rs.getString("name"),
                        rs.getString("grade"),
                        rs.getString("status")))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    calendar.ensure(from, to);
    var start = LessonCalendar.startOf(from);
    var until = LessonCalendar.startOf(to.plusDays(1));

    List<Schedule> schedules = schedules(studentId, from, to);

    Instant now = Instant.now();
    TreeMap<LocalDate, Day> days = new TreeMap<>();
    jdbc.sql(
            """
            select l.id, l.starts_at, l.ends_at, l.type, l.status, coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end) as class_name,
                   coalesce(s.name, '개인') as subject, a.status as attendance, a.memo
              from lesson l
              left join class_group cg on cg.id = l.class_group_id
              left join course c on c.id = cg.course_id
              left join subject s on s.id = c.subject_id
              left join attendance a on a.lesson_id = l.id and a.student_id = ?
             where l.starts_at >= ? and l.starts_at < ?
               and (a.id is not null or exists (
                     select 1 from lesson_roster lr join student st on st.id = lr.student_id and st.status = 'ENROLLED'
                      where lr.student_id = ? and lr.lesson_id = l.id))
             order by l.starts_at, cg.name nulls first
            """)
        .params(studentId, start, until, studentId)
        .query()
        .listOfRows()
        .forEach(
            r -> {
              Instant startsAt = ((Timestamp) r.get("starts_at")).toInstant();
              Instant endsAt = ((Timestamp) r.get("ends_at")).toInstant();
              ZonedDateTime s = startsAt.atZone(LessonCalendar.KST);
              String state =
                  "CANCELED".equals(r.get("status"))
                      ? "CANCELED"
                      : !endsAt.isAfter(now)
                          ? "DONE"
                          : !startsAt.isAfter(now) ? "ONGOING" : "UPCOMING";
              day(days, s.toLocalDate())
                  .lessons()
                  .add(
                      new LessonRow(
                          (UUID) r.get("id"),
                          (String) r.get("class_name"),
                          (String) r.get("subject"),
                          HM.format(s),
                          HM.format(endsAt.atZone(LessonCalendar.KST)),
                          (String) r.get("type"),
                          state,
                          (String) r.get("attendance"),
                          (String) r.get("memo")));
            });
    jdbc.sql(
            """
            select id, direction, method, checked_at from checkin_log
             where student_id = ? and checked_at >= ? and checked_at < ? order by checked_at
            """)
        .params(studentId, start, until)
        .query(
            (rs, i) ->
                new CheckinRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("direction"),
                    rs.getString("method"),
                    rs.getTimestamp("checked_at").toInstant()))
        .list()
        .forEach(
            c ->
                day(days, c.checkedAt().atZone(LessonCalendar.KST).toLocalDate())
                    .checkins()
                    .add(c));

    List<Day> list = new ArrayList<>(days.values());
    return new Report(student, from, to, schedules, summarize(list), list);
  }

  private List<Schedule> schedules(UUID studentId, LocalDate from, LocalDate to) {
    Map<UUID, Schedule> byEnrollment = new LinkedHashMap<>();
    jdbc.sql(
            """
            select e.id as enrollment_id, cg.id as class_group_id, cg.name as class_name, s.name as subject,
                   tm.display_name as teacher, e.start_date, e.end_date,
                   cs.day_of_week, cs.start_time, cs.end_time, cr.name as room
              from enrollment e
              join class_group cg on cg.id = e.class_group_id
              join course c on c.id = cg.course_id
              join subject s on s.id = c.subject_id
              left join tenant_member tm on tm.id = cg.teacher_member_id
              left join class_schedule cs on cs.class_group_id = cg.id
                    and cs.valid_from <= least(?::date, coalesce(e.end_date, ?::date))
                    and (cs.valid_to is null or cs.valid_to >= greatest(?::date, e.start_date))
              left join classroom cr on cr.id = cs.classroom_id
             where e.student_id = ? and e.start_date <= ? and (e.end_date is null or e.end_date >= ?)
             order by e.start_date, cg.name, cs.day_of_week, cs.start_time
            """)
        .params(to, to, from, studentId, to, from)
        .query()
        .listOfRows()
        .forEach(
            r -> {
              Schedule sc =
                  byEnrollment.computeIfAbsent(
                      (UUID) r.get("enrollment_id"),
                      k ->
                          new Schedule(
                              (UUID) r.get("class_group_id"),
                              (String) r.get("class_name"),
                              (String) r.get("subject"),
                              r.get("teacher") == null ? "-" : (String) r.get("teacher"),
                              ((Date) r.get("start_date")).toLocalDate(),
                              r.get("end_date") == null
                                  ? null
                                  : ((Date) r.get("end_date")).toLocalDate(),
                              new ArrayList<>()));
              if (r.get("day_of_week") != null) {
                sc.slots()
                    .add(
                        new Slot(
                            ((Number) r.get("day_of_week")).intValue(),
                            HM.format(((Time) r.get("start_time")).toLocalTime()),
                            HM.format(((Time) r.get("end_time")).toLocalTime()),
                            r.get("room") == null ? "-" : (String) r.get("room")));
              }
            });
    List<Schedule> out = new ArrayList<>(byEnrollment.values());
    // 반 없이 지정한 개인 수업시간 (기간 안에 유효했던 것). 기간별로 한 줄씩
    Map<String, Schedule> personal = new LinkedHashMap<>();
    jdbc.sql(
            """
            select kind, valid_from, valid_to, day_of_week, start_time, end_time from student_schedule
             where student_id = ? and valid_from <= ? and (valid_to is null or valid_to >= ?)
             order by kind desc, valid_from, day_of_week, start_time
            """)
        .params(studentId, to, from)
        .query()
        .listOfRows()
        .forEach(
            r -> {
              LocalDate vf = ((Date) r.get("valid_from")).toLocalDate();
              LocalDate vt =
                  r.get("valid_to") == null ? null : ((Date) r.get("valid_to")).toLocalDate();
              boolean clinic = "CLINIC".equals(r.get("kind"));
              personal
                  .computeIfAbsent(
                      r.get("kind") + "|" + vf + "~" + vt,
                      k ->
                          new Schedule(
                              null,
                              clinic ? LessonController.CLINIC : LessonController.PERSONAL,
                              clinic ? "클리닉" : "개인",
                              "-",
                              vf,
                              vt,
                              new ArrayList<>()))
                  .slots()
                  .add(
                      new Slot(
                          ((Number) r.get("day_of_week")).intValue(),
                          HM.format(((Time) r.get("start_time")).toLocalTime()),
                          HM.format(((Time) r.get("end_time")).toLocalTime()),
                          "-"));
            });
    out.addAll(personal.values());
    return List.copyOf(out);
  }

  static Summary summarize(List<Day> days) {
    int scheduled = 0;
    int present = 0;
    int late = 0;
    int earlyLeave = 0;
    int absent = 0;
    int excused = 0;
    int unchecked = 0;
    int upcoming = 0;
    int canceled = 0;
    int checkinDays = 0;
    int offScheduleDays = 0;
    for (Day d : days) {
      boolean arrived = d.checkins().stream().anyMatch(c -> "IN".equals(c.direction()));
      if (arrived) {
        checkinDays++;
      }
      boolean hasLesson = false;
      for (LessonRow l : d.lessons()) {
        if ("CANCELED".equals(l.state())) {
          canceled++;
          continue;
        }
        hasLesson = true;
        scheduled++;
        if (l.attendance() == null) {
          if ("DONE".equals(l.state())) {
            unchecked++;
          } else {
            upcoming++;
          }
          continue;
        }
        switch (l.attendance()) {
          case "PRESENT" -> present++;
          case "LATE" -> late++;
          case "EARLY_LEAVE" -> earlyLeave++;
          case "ABSENT" -> absent++;
          case "EXCUSED" -> excused++;
          default -> {}
        }
      }
      if (arrived && !hasLesson) {
        offScheduleDays++;
      }
    }
    int attended = present + late + earlyLeave;
    int checked = attended + absent + excused;
    double rate = checked == 0 ? 0 : Math.round(1000.0 * attended / checked) / 10.0;
    return new Summary(
        scheduled,
        attended,
        present,
        late,
        earlyLeave,
        absent,
        excused,
        unchecked,
        upcoming,
        canceled,
        checkinDays,
        offScheduleDays,
        rate);
  }

  private static Day day(TreeMap<LocalDate, Day> days, LocalDate date) {
    return days.computeIfAbsent(date, d -> new Day(d, new ArrayList<>(), new ArrayList<>()));
  }
}
