package com.sigma.lesson;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Date;
import java.sql.Time;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 수업 관리 > 수업시간관리: 학생 개인별 주간 수업시간 (student_schedule).
 *
 * <p>반을 거치지 않고 학생에게 요일·시간을 바로 지정한다. 반에 배정된 학생은 반 시간표도 함께 보여 준다(반 시간표는 반 관리에서 바꾼다). 수업일이 바뀌면 적용
 * 시작일부터 새 수업시간을 넣고(종료일 없음), 이전 수업시간은 그 전날로 자동 종료되어 이력으로 남는다. 개인 수업 회차는 {@link LessonCalendar}가 만든다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class StudentScheduleController {

  private static final String HHMM = "^([01]\\d|2[0-3]):[0-5]\\d$";
  private static final String KINDS = "^(LESSON|CLINIC)$";

  /**
   * @param kind LESSON 본수업(기본) / CLINIC 클리닉
   */
  record Slot(
      @Min(1) @Max(7) int dayOfWeek,
      @NotNull @Pattern(regexp = HHMM, message = "시각은 HH:mm 형식입니다") String startTime,
      @NotNull @Pattern(regexp = HHMM, message = "시각은 HH:mm 형식입니다") String endTime,
      @Pattern(regexp = KINDS, message = "종류는 LESSON 또는 CLINIC 입니다") String kind) {

    String kindOrDefault() {
      return kind == null ? "LESSON" : kind;
    }
  }

  /** 개인 수업시간 한 줄 (요일 하나) */
  record PersonalRow(
      UUID id,
      String kind,
      int dayOfWeek,
      String startTime,
      String endTime,
      LocalDate validFrom,
      LocalDate validTo,
      String memo) {}

  /** 반 시간표에서 온 수업시간 (읽기 전용) */
  record ClassRow(
      UUID classGroupId,
      String className,
      int dayOfWeek,
      String startTime,
      String endTime,
      LocalDate validFrom,
      LocalDate validTo) {}

  /**
   * @param personal 기준일에 유효한 개인 수업시간
   * @param classes 기준일에 수강 중인 반의 시간표
   * @param upcoming 기준일 이후에 시작하는 개인 수업시간이 있음 (예약된 변경)
   */
  record StudentRow(
      UUID id,
      String studentNo,
      String name,
      String grade,
      String schoolName,
      List<PersonalRow> personal,
      List<ClassRow> classes,
      boolean upcoming) {}

  /** 한 학생의 전체 이력 */
  record Detail(
      UUID id,
      String studentNo,
      String name,
      String grade,
      List<PersonalRow> personal,
      List<ClassRow> classes) {}

  /**
   * 수업시간 신규 기입: validFrom 부터 이 수업시간으로 바꾼다 (종료일은 받지 않는다 — 다음 신규 기입 전날까지 계속). 이전 수업시간은 validFrom 전날로
   * 자동 종료되고, validFrom 이후에 시작하던 수업시간은 지운다. slots 가 비면 그날부터 개인 수업 없음.
   */
  record Apply(
      @NotNull(message = "적용 시작일을 넣으세요") LocalDate validFrom,
      @NotNull @Size(max = 42) @Valid List<Slot> slots,
      @Size(max = 200) String memo) {}

  /** 한 줄 직접 수정 (종류·요일·시간·시작일). 종료일은 신규 기입 때 자동으로만 정해지므로 바꾸지 않는다 */
  record Update(
      @Pattern(regexp = KINDS, message = "종류는 LESSON 또는 CLINIC 입니다") String kind,
      @Min(1) @Max(7) int dayOfWeek,
      @NotNull @Pattern(regexp = HHMM, message = "시각은 HH:mm 형식입니다") String startTime,
      @NotNull @Pattern(regexp = HHMM, message = "시각은 HH:mm 형식입니다") String endTime,
      @NotNull(message = "시작일을 넣으세요") LocalDate validFrom,
      @Size(max = 200) String memo) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final LessonCalendar lessonCalendar;

  StudentScheduleController(
      DataSource dataSource, AccessGuard guard, LessonCalendar lessonCalendar) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.lessonCalendar = lessonCalendar;
  }

  /** 재원생 전체의 기준일(date, 기본 오늘) 수업시간 */
  @GetMapping("/student-schedules")
  @Transactional(readOnly = true)
  List<StudentRow> list(@RequestParam(required = false) LocalDate date) {
    guard.read(Permission.CLASS_READ);
    LocalDate day = date != null ? date : LessonCalendar.today();
    Map<UUID, List<PersonalRow>> personal = new LinkedHashMap<>();
    jdbc.sql(
            """
            select id, student_id, kind, day_of_week, start_time, end_time, valid_from, valid_to, memo from student_schedule
             where valid_from <= ? and (valid_to is null or valid_to >= ?)
             order by day_of_week, start_time
            """)
        .params(day, day)
        .query()
        .listOfRows()
        .forEach(
            r ->
                personal
                    .computeIfAbsent((UUID) r.get("student_id"), k -> new ArrayList<>())
                    .add(personalRow(r)));
    Map<UUID, List<ClassRow>> classes = new LinkedHashMap<>();
    classRows(
        """
        where e.start_date <= ? and (e.end_date is null or e.end_date >= ?)
          and cs.valid_from <= ? and (cs.valid_to is null or cs.valid_to >= ?)
        """,
        List.of(day, day, day, day),
        classes);
    Set<UUID> upcoming =
        new HashSet<>(
            jdbc.sql("select distinct student_id from student_schedule where valid_from > ?")
                .param(day)
                .query(UUID.class)
                .list());
    return jdbc.sql(
            """
            select s.id, s.student_no, s.name, s.grade, s.school_name from student s
             where s.status = 'ENROLLED' or exists (
                   select 1 from student_schedule ss where ss.student_id = s.id
                      and ss.valid_from <= ? and (ss.valid_to is null or ss.valid_to >= ?))
             order by s.name, s.student_no
            """)
        .params(day, day)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              return new StudentRow(
                  id,
                  rs.getString("student_no"),
                  rs.getString("name"),
                  rs.getString("grade"),
                  rs.getString("school_name"),
                  personal.getOrDefault(id, List.of()),
                  classes.getOrDefault(id, List.of()),
                  upcoming.contains(id));
            })
        .list();
  }

  /** 한 학생의 개인 수업시간 전체 이력과 현재 반 시간표 */
  @GetMapping("/students/{id}/schedules")
  @Transactional(readOnly = true)
  Detail detail(@PathVariable UUID id) {
    guard.read(Permission.CLASS_READ);
    var student =
        jdbc
            .sql("select id, student_no, name, grade from student where id = ?")
            .param(id)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    List<PersonalRow> personal =
        jdbc
            .sql(
                """
                select id, kind, day_of_week, start_time, end_time, valid_from, valid_to, memo from student_schedule
                 where student_id = ? order by valid_from desc, day_of_week, start_time
                """)
            .param(id)
            .query()
            .listOfRows()
            .stream()
            .map(StudentScheduleController::personalRow)
            .toList();
    Map<UUID, List<ClassRow>> classes = new LinkedHashMap<>();
    classRows(
        """
        where e.student_id = ? and (e.end_date is null or e.end_date >= current_date)
          and (cs.valid_to is null or cs.valid_to >= current_date)
        """,
        List.of(id),
        classes);
    return new Detail(
        id,
        (String) student.get("student_no"),
        (String) student.get("name"),
        (String) student.get("grade"),
        personal,
        classes.getOrDefault(id, List.of()));
  }

  /** 수업시간 변경 적용 (추가 포함). 겹치는 기존 수업시간은 유효기간을 잘라 이력으로 남긴다 */
  @PostMapping("/students/{id}/schedules")
  @Transactional
  Detail apply(@PathVariable UUID id, @Valid @RequestBody Apply r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    requireStudent(id);
    LocalDate from = r.validFrom();
    Set<String> seen = new HashSet<>();
    for (Slot s : r.slots()) {
      validateTimes(s.startTime(), s.endTime());
      if (!seen.add(s.dayOfWeek() + "/" + s.startTime())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 요일·시작 시각이 두 번 들어 있습니다.");
      }
    }
    String memo = r.memo() == null || r.memo().isBlank() ? null : r.memo().strip();

    // 이전 수업시간은 신규 기입 전날로 종료, 신규 기입일 이후에 시작하던 수업시간은 지운다
    jdbc.sql(
            """
            update student_schedule set valid_to = ?, updated_at = now()
             where student_id = ? and valid_from < ? and (valid_to is null or valid_to >= ?)
            """)
        .params(from.minusDays(1), id, from, from)
        .update();
    jdbc.sql("delete from student_schedule where student_id = ? and valid_from >= ?")
        .params(id, from)
        .update();
    for (Slot s : r.slots()) {
      insert(user, id, s.kindOrDefault(), s.dayOfWeek(), s.startTime(), s.endTime(), from, memo);
    }
    resync();
    return detail(id);
  }

  /** 한 줄 직접 수정 */
  @PutMapping("/student-schedules/{rowId}")
  @Transactional
  Detail update(@PathVariable UUID rowId, @Valid @RequestBody Update r) {
    guard.write(Permission.CLASS_WRITE);
    validateTimes(r.startTime(), r.endTime());
    UUID studentId = studentOf(rowId);
    jdbc.sql(
            """
            update student_schedule set kind = coalesce(?, kind), day_of_week = ?, start_time = ?::time, end_time = ?::time,
                   valid_from = ?, memo = ?, updated_at = now()
             where id = ?
            """)
        .params(
            r.kind(),
            r.dayOfWeek(),
            r.startTime(),
            r.endTime(),
            r.validFrom(),
            r.memo() == null || r.memo().isBlank() ? null : r.memo().strip(),
            rowId)
        .update();
    resync();
    return detail(studentId);
  }

  @DeleteMapping("/student-schedules/{rowId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID rowId) {
    guard.write(Permission.CLASS_WRITE);
    studentOf(rowId);
    jdbc.sql("delete from student_schedule where id = ?").param(rowId).update();
    resync();
  }

  // =====================================================================
  private void insert(
      CurrentUser user,
      UUID studentId,
      String kind,
      int day,
      String start,
      String end,
      LocalDate from,
      String memo) {
    jdbc.sql(
            """
            insert into student_schedule (tenant_id, student_id, kind, day_of_week, start_time, end_time, valid_from, memo, created_by)
            values (?, ?, ?, ?, ?::time, ?::time, ?, ?, ?)
            """)
        .params(user.tenantId(), studentId, kind, day, start, end, from, memo, user.memberId())
        .update();
  }

  /**
   * 수업시간이 바뀐 뒤: 대상 학생이 없어진 개인 수업 회차(출결·보강·학습 기록 없는 것)를 지우고 오늘 회차를 다시 만든다. 다른 날짜의 회차는 조회할 때 만들어진다.
   */
  private void resync() {
    jdbc.sql(
            """
            delete from lesson l
             where l.class_group_id is null and l.type = 'REGULAR'
               and not exists (select 1 from lesson_roster lr where lr.lesson_id = l.id)
               and not exists (select 1 from attendance a where a.lesson_id = l.id)
               and not exists (select 1 from lesson m where m.original_lesson_id = l.id)
               and not exists (select 1 from study_log sl where sl.class_lesson_id = l.id)
            """)
        .update();
    LocalDate today = LessonCalendar.today();
    lessonCalendar.ensure(today, today);
  }

  private void classRows(String where, List<Object> params, Map<UUID, List<ClassRow>> out) {
    jdbc.sql(
            """
            select e.student_id, cg.id, cg.name, cs.day_of_week, cs.start_time, cs.end_time,
                   greatest(cs.valid_from, e.start_date) as valid_from,
                   case when cs.valid_to is null then e.end_date when e.end_date is null then cs.valid_to
                        else least(cs.valid_to, e.end_date) end as valid_to
              from enrollment e
              join class_group cg on cg.id = e.class_group_id and cg.status = 'ACTIVE'
              join class_schedule cs on cs.class_group_id = cg.id
            """
                + where
                + " order by cs.day_of_week, cs.start_time, cg.name")
        .params(params)
        .query()
        .listOfRows()
        .forEach(
            r ->
                out.computeIfAbsent((UUID) r.get("student_id"), k -> new ArrayList<>())
                    .add(
                        new ClassRow(
                            (UUID) r.get("id"),
                            (String) r.get("name"),
                            ((Number) r.get("day_of_week")).intValue(),
                            hm((Time) r.get("start_time")),
                            hm((Time) r.get("end_time")),
                            ((Date) r.get("valid_from")).toLocalDate(),
                            r.get("valid_to") == null
                                ? null
                                : ((Date) r.get("valid_to")).toLocalDate())));
  }

  private static PersonalRow personalRow(Map<String, Object> r) {
    return new PersonalRow(
        (UUID) r.get("id"),
        (String) r.get("kind"),
        ((Number) r.get("day_of_week")).intValue(),
        hm((Time) r.get("start_time")),
        hm((Time) r.get("end_time")),
        ((Date) r.get("valid_from")).toLocalDate(),
        r.get("valid_to") == null ? null : ((Date) r.get("valid_to")).toLocalDate(),
        (String) r.get("memo"));
  }

  private void requireStudent(UUID id) {
    if (!jdbc.sql("select exists (select 1 from student where id = ?)")
        .param(id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
  }

  private UUID studentOf(UUID rowId) {
    return jdbc.sql("select student_id from student_schedule where id = ?")
        .param(rowId)
        .query(UUID.class)
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "수업시간을 찾을 수 없습니다."));
  }

  private static void validateTimes(String start, String end) {
    if (!LocalTime.parse(end).isAfter(LocalTime.parse(start))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "끝나는 시각이 시작 시각보다 늦어야 합니다.");
    }
  }

  private static String hm(Time t) {
    return t == null ? null : t.toLocalTime().toString().substring(0, 5);
  }
}
