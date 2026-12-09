package com.sigma.lesson;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
 * 반과 주간 시간표 (FR-AC-031, 033). 반을 만들면 과정(course)을 함께 만들고, 수업 회차는 {@link LessonCalendar}가 만든다.
 *
 * <p>학생 배정·해제와 학생별 수강료는 학생 화면(student·billing 모듈)에서 한다. 수강생이 있는 반은 종료할 수 없다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class ClassGroupController {

  private static final String[] DAY = {"", "월", "화", "수", "목", "금", "토", "일"};

  record Slot(
      @Min(1) @Max(7) int dayOfWeek,
      @NotNull @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "시각은 HH:mm 형식입니다")
          String startTime,
      @NotNull @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "시각은 HH:mm 형식입니다")
          String endTime,
      UUID classroomId) {}

  record ClassGroupRow(
      UUID id,
      String name,
      UUID courseId,
      UUID subjectId,
      String grade,
      UUID teacherId,
      int capacity,
      long tuition,
      LocalDate startDate,
      String status,
      List<Slot> schedule,
      String teacher,
      String subject,
      int enrolled,
      String scheduleText,
      String textbook,
      List<Member> students) {}

  /** 반 수강생 (시간표에 이름으로 보인다) */
  record Member(UUID id, String name, String grade) {}

  record TeacherChange(UUID teacherId) {}

  record RosterRow(
      UUID id,
      String name,
      String grade,
      String schoolName,
      LocalDate startDate,
      double attendanceRate,
      UUID enrollmentId,
      long defaultAmount,
      Long tuitionAmount,
      long discount) {}

  record CreateClassGroup(
      @NotBlank(message = "반 이름을 입력하세요") @Size(max = 50) String name,
      @NotNull(message = "과목을 선택하세요") UUID subjectId,
      @Size(max = 10) String grade,
      UUID teacherId,
      @Min(value = 1, message = "정원은 1명 이상입니다") @Max(500) int capacity,
      @Min(value = 0, message = "수강료는 0원 이상입니다") long tuition,
      @Size(max = 100) String textbook,
      @NotEmpty(message = "수업 요일·시간을 하나 이상 넣으세요") @Valid List<Slot> schedule) {}

  /** 반 정보 수정. capacity가 null이면 정원 제한 없음. 기본 수강료는 수납 모듈(PUT .../tuition)에서 바꾼다 */
  record UpdateClassGroup(
      @NotBlank(message = "반 이름을 입력하세요") @Size(max = 50) String name,
      @NotNull(message = "과목을 선택하세요") UUID subjectId,
      @Size(max = 10) String grade,
      UUID teacherId,
      @Min(value = 1, message = "정원은 1명 이상입니다") @Max(500) Integer capacity,
      @Size(max = 100) String textbook,
      @NotEmpty(message = "수업 요일·시간을 하나 이상 넣으세요") @Valid List<Slot> schedule) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final LessonCalendar lessonCalendar;

  ClassGroupController(DataSource dataSource, AccessGuard guard, LessonCalendar lessonCalendar) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.lessonCalendar = lessonCalendar;
  }

  @GetMapping("/class-groups")
  @Transactional(readOnly = true)
  List<ClassGroupRow> list() {
    guard.read(Permission.CLASS_READ);
    Map<UUID, List<Slot>> slots =
        jdbc
            .sql(
                """
                select class_group_id, day_of_week, start_time, end_time, classroom_id from class_schedule
                 where valid_to is null or valid_to >= current_date order by day_of_week, start_time
                """)
            .query(
                (rs, i) ->
                    Map.entry(
                        rs.getObject("class_group_id", UUID.class),
                        new Slot(
                            rs.getInt("day_of_week"),
                            hm(rs.getObject("start_time", LocalTime.class)),
                            hm(rs.getObject("end_time", LocalTime.class)),
                            rs.getObject("classroom_id", UUID.class))))
            .list()
            .stream()
            .collect(
                Collectors.groupingBy(
                    Map.Entry::getKey,
                    LinkedHashMap::new,
                    Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
    Map<UUID, List<Member>> members = new LinkedHashMap<>();
    jdbc.sql(
            """
            select e.class_group_id, st.id, st.name, st.grade
              from enrollment e join student st on st.id = e.student_id
             where e.end_date is null and st.status = 'ENROLLED'
             order by st.name
            """)
        .query(
            (rs, i) ->
                members
                    .computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                    .add(
                        new Member(
                            rs.getObject(2, UUID.class),
                            rs.getString(3),
                            rs.getString(4) == null ? "" : rs.getString(4))))
        .list();
    return jdbc.sql(
            """
            select cg.id, cg.name, cg.course_id, c.subject_id, cg.grade, cg.teacher_member_id, coalesce(cg.capacity, 0) as capacity,
                   cg.tuition_amount, cg.start_date, cg.status, tm.display_name as teacher, s.name as subject, c.textbook,
                   (select count(*) from enrollment e join student st on st.id = e.student_id
                     where e.class_group_id = cg.id and e.end_date is null and st.status = 'ENROLLED') as enrolled
              from class_group cg
              join course c on c.id = cg.course_id
              join subject s on s.id = c.subject_id
              left join tenant_member tm on tm.id = cg.teacher_member_id
             order by cg.status, s.sort_order, s.name, cg.name
            """)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              List<Slot> schedule = slots.getOrDefault(id, List.of());
              return new ClassGroupRow(
                  id,
                  rs.getString("name"),
                  rs.getObject("course_id", UUID.class),
                  rs.getObject("subject_id", UUID.class),
                  rs.getString("grade") == null ? "" : rs.getString("grade"),
                  rs.getObject("teacher_member_id", UUID.class),
                  rs.getInt("capacity"),
                  rs.getLong("tuition_amount"),
                  rs.getObject("start_date", LocalDate.class),
                  rs.getString("status"),
                  schedule,
                  rs.getString("teacher") == null ? "-" : rs.getString("teacher"),
                  rs.getString("subject"),
                  rs.getInt("enrolled"),
                  scheduleText(schedule),
                  rs.getString("textbook") == null ? "" : rs.getString("textbook"),
                  members.getOrDefault(id, List.of()));
            })
        .list();
  }

  @GetMapping("/class-groups/{id}/roster")
  @Transactional(readOnly = true)
  List<RosterRow> roster(@PathVariable UUID id) {
    guard.read(Permission.CLASS_READ);
    return jdbc.sql(
            """
            select st.id, st.name, st.grade, st.school_name, e.start_date,
                   (select case when count(*) = 0 then 100
                                else 100.0 * count(*) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) / count(*) end
                      from attendance a join lesson l on l.id = a.lesson_id
                     where a.student_id = st.id and l.class_group_id = e.class_group_id) as rate,
                   e.id as enrollment_id, cg.tuition_amount, t.amount, t.discount_amount
              from enrollment e join student st on st.id = e.student_id
              join class_group cg on cg.id = e.class_group_id
              left join lateral (
                select amount, discount_amount from student_tuition t
                 where t.student_id = e.student_id and t.class_group_id = e.class_group_id
                   and (t.end_month is null or t.end_month >= date_trunc('month', current_date)::date)
                 order by t.start_month desc limit 1) t on true
             where e.class_group_id = ? and e.end_date is null and st.status = 'ENROLLED'
             order by st.name
            """)
        .param(id)
        .query(
            (rs, i) ->
                new RosterRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("grade") == null ? "" : rs.getString("grade"),
                    rs.getString("school_name") == null ? "" : rs.getString("school_name"),
                    rs.getObject("start_date", LocalDate.class),
                    Math.round(rs.getDouble("rate") * 10) / 10.0,
                    rs.getObject("enrollment_id", UUID.class),
                    rs.getLong("tuition_amount"),
                    rs.getObject("amount", Long.class),
                    rs.getLong("discount_amount")))
        .list();
  }

  @PostMapping("/class-groups")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody CreateClassGroup r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    for (Slot s : r.schedule()) {
      if (!LocalTime.parse(s.endTime()).isAfter(LocalTime.parse(s.startTime()))) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "끝나는 시각이 시작 시각보다 늦어야 합니다.");
      }
    }
    if (!jdbc.sql("select exists (select 1 from subject where id = ?)")
        .param(r.subjectId())
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과목을 찾을 수 없습니다.");
    }
    if (r.teacherId() != null
        && !jdbc.sql(
                "select exists (select 1 from tenant_member where id = ? and status = 'ACTIVE')")
            .param(r.teacherId())
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "강사를 찾을 수 없습니다.");
    }
    LocalDate start = LessonCalendar.today();
    UUID courseId =
        jdbc.sql(
                "insert into course (tenant_id, subject_id, name, textbook) values (?, ?, ?, ?) returning id")
            .params(
                user.tenantId(),
                r.subjectId(),
                r.name().strip() + " 과정",
                r.textbook() == null || r.textbook().isBlank() ? null : r.textbook().strip())
            .query(UUID.class)
            .single();
    UUID classId =
        jdbc.sql(
                """
                insert into class_group (tenant_id, branch_id, course_id, name, teacher_member_id, capacity, start_date,
                                         tuition_amount, grade)
                values (?, (select id from branch where is_default), ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                courseId,
                r.name().strip(),
                r.teacherId(),
                r.capacity(),
                start,
                r.tuition(),
                r.grade() == null || r.grade().isBlank() ? null : r.grade().strip())
            .query(UUID.class)
            .single();
    for (Slot s : r.schedule()) {
      jdbc.sql(
              """
              insert into class_schedule (tenant_id, class_group_id, day_of_week, start_time, end_time, classroom_id, valid_from)
              values (?, ?, ?, ?::time, ?::time, ?, ?)
              """)
          .params(
              user.tenantId(),
              classId,
              s.dayOfWeek(),
              s.startTime(),
              s.endTime(),
              s.classroomId(),
              start)
          .update();
    }
    return classId;
  }

  /**
   * 반 정보 수정 (운영 중인 반만). 담당 강사는 앞으로의 회차에 반영한다. 시간표가 바뀌면 오늘부터 새 시간표를 적용한다: 이전 시간표는 어제까지로 끝내고, 오늘 이후
   * 회차 중 출결 기록이 없는 정규 회차는 지운 뒤 새 시간표로 다시 만든다(출결이 있는 회차는 그대로 둔다).
   */
  @PutMapping("/class-groups/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody UpdateClassGroup r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    validateSlots(r.schedule());
    UUID courseId =
        jdbc.sql("select course_id from class_group where id = ? and status = 'ACTIVE' for update")
            .param(id)
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "운영 중인 반을 찾을 수 없습니다."));
    requireSubject(r.subjectId());
    requireTeacher(r.teacherId());
    int enrolled =
        jdbc.sql(
                """
                select count(*) from enrollment e join student st on st.id = e.student_id
                 where e.class_group_id = ? and e.end_date is null and st.status = 'ENROLLED'
                """)
            .param(id)
            .query(Integer.class)
            .single();
    if (r.capacity() != null && r.capacity() < enrolled) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          "정원(" + r.capacity() + "명)을 현재 수강생 " + enrolled + "명보다 적게 정할 수 없습니다.");
    }
    String name = r.name().strip();
    String textbook = r.textbook() == null || r.textbook().isBlank() ? null : r.textbook().strip();
    // 과정은 반을 만들 때 반마다 하나씩 만든다. 다른 반과 함께 쓰는 과정이면 이 반 전용 과정을 새로 만든다
    boolean shared =
        jdbc.sql("select exists (select 1 from class_group where course_id = ? and id <> ?)")
            .params(courseId, id)
            .query(Boolean.class)
            .single();
    if (shared) {
      courseId =
          jdbc.sql(
                  "insert into course (tenant_id, subject_id, name, textbook) values (?, ?, ?, ?) returning id")
              .params(user.tenantId(), r.subjectId(), name + " 과정", textbook)
              .query(UUID.class)
              .single();
    } else {
      jdbc.sql(
              "update course set subject_id = ?, name = ?, textbook = ?, updated_at = now() where id = ?")
          .params(r.subjectId(), name + " 과정", textbook, courseId)
          .update();
    }
    jdbc.sql(
            """
            update class_group set name = ?, course_id = ?, grade = ?, teacher_member_id = ?, capacity = ?, updated_at = now()
             where id = ?
            """)
        .params(
            name,
            courseId,
            r.grade() == null || r.grade().isBlank() ? null : r.grade().strip(),
            r.teacherId(),
            r.capacity(),
            id)
        .update();
    jdbc.sql(
            "update lesson set teacher_member_id = ? where class_group_id = ? and starts_at >= now()")
        .params(r.teacherId(), id)
        .update();
    if (!r.schedule().stream().sorted(SLOT_ORDER).toList().equals(currentSlots(id))) {
      replaceSchedule(user.tenantId(), id, r.schedule());
    }
  }

  /** 담당 강사 변경. 앞으로의 수업 회차에도 반영한다 (지난 회차는 그대로) */
  @PutMapping("/class-groups/{id}/teacher")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void changeTeacher(@PathVariable UUID id, @RequestBody TeacherChange r) {
    guard.write(Permission.CLASS_WRITE);
    if (r.teacherId() != null
        && !jdbc.sql(
                "select exists (select 1 from tenant_member where id = ? and status = 'ACTIVE')")
            .param(r.teacherId())
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "강사를 찾을 수 없습니다.");
    }
    int n =
        jdbc.sql(
                "update class_group set teacher_member_id = ?, updated_at = now() where id = ? and status = 'ACTIVE'")
            .params(r.teacherId(), id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "운영 중인 반을 찾을 수 없습니다.");
    }
    jdbc.sql(
            "update lesson set teacher_member_id = ? where class_group_id = ? and starts_at >= now()")
        .params(r.teacherId(), id)
        .update();
  }

  /** 반 종료: 수강생이 없을 때만. 앞으로의 회차(출결 기록 없는 것)는 지운다 */
  @PostMapping("/class-groups/{id}/close")
  @Transactional
  void close(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    int enrolled =
        jdbc.sql("select count(*) from enrollment where class_group_id = ? and end_date is null")
            .param(id)
            .query(Integer.class)
            .single();
    if (enrolled > 0) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "수강생 " + enrolled + "명이 있어 종료할 수 없습니다. 학생 화면에서 반 배정을 먼저 끝내세요.");
    }
    if (jdbc.sql(
                "update class_group set status = 'CLOSED', end_date = ?, updated_at = now() where id = ? and status = 'ACTIVE'")
            .params(LessonCalendar.today(), id)
            .update()
        == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "운영 중인 반을 찾을 수 없습니다.");
    }
    jdbc.sql(
            "delete from lesson l where l.class_group_id = ? and l.starts_at > now() and not exists (select 1 from attendance a where a.lesson_id = l.id)")
        .param(id)
        .update();
  }

  private static void validateSlots(List<Slot> schedule) {
    for (Slot s : schedule) {
      if (!LocalTime.parse(s.endTime()).isAfter(LocalTime.parse(s.startTime()))) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "끝나는 시각이 시작 시각보다 늦어야 합니다.");
      }
    }
  }

  private void requireSubject(UUID subjectId) {
    if (!jdbc.sql("select exists (select 1 from subject where id = ?)")
        .param(subjectId)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과목을 찾을 수 없습니다.");
    }
  }

  private void requireTeacher(UUID teacherId) {
    if (teacherId != null
        && !jdbc.sql(
                "select exists (select 1 from tenant_member where id = ? and status = 'ACTIVE')")
            .param(teacherId)
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "강사를 찾을 수 없습니다.");
    }
  }

  private static final Comparator<Slot> SLOT_ORDER =
      Comparator.comparingInt(Slot::dayOfWeek)
          .thenComparing(Slot::startTime)
          .thenComparing(Slot::endTime);

  /** 오늘 적용 중인 시간표 (요일·시작 시각 순) */
  private List<Slot> currentSlots(UUID classGroupId) {
    return jdbc
        .sql(
            """
            select day_of_week, start_time, end_time, classroom_id from class_schedule
             where class_group_id = ? and valid_from <= ? and (valid_to is null or valid_to >= ?)
            """)
        .params(classGroupId, LessonCalendar.today(), LessonCalendar.today())
        .query(
            (rs, i) ->
                new Slot(
                    rs.getInt("day_of_week"),
                    hm(rs.getObject("start_time", LocalTime.class)),
                    hm(rs.getObject("end_time", LocalTime.class)),
                    rs.getObject("classroom_id", UUID.class)))
        .list()
        .stream()
        .sorted(SLOT_ORDER)
        .toList();
  }

  /** 오늘부터 새 시간표 적용. 출결·보강·학습 기록이 걸린 회차는 남긴다 */
  private void replaceSchedule(UUID tenantId, UUID classGroupId, List<Slot> schedule) {
    LocalDate today = LessonCalendar.today();
    jdbc.sql("delete from class_schedule where class_group_id = ? and valid_from >= ?")
        .params(classGroupId, today)
        .update();
    jdbc.sql(
            "update class_schedule set valid_to = ?, updated_at = now() where class_group_id = ? and (valid_to is null or valid_to >= ?)")
        .params(today.minusDays(1), classGroupId, today)
        .update();
    for (Slot s : schedule.stream().sorted(SLOT_ORDER).toList()) {
      jdbc.sql(
              """
              insert into class_schedule (tenant_id, class_group_id, day_of_week, start_time, end_time, classroom_id, valid_from)
              values (?, ?, ?, ?::time, ?::time, ?, ?)
              """)
          .params(
              tenantId,
              classGroupId,
              s.dayOfWeek(),
              s.startTime(),
              s.endTime(),
              s.classroomId(),
              today)
          .update();
    }
    jdbc.sql(
            """
            delete from lesson l
             where l.class_group_id = ? and l.type = 'REGULAR' and l.starts_at >= ?
               and not exists (select 1 from attendance a where a.lesson_id = l.id)
               and not exists (select 1 from lesson m where m.original_lesson_id = l.id)
               and not exists (select 1 from study_log sl where sl.class_lesson_id = l.id)
            """)
        .params(classGroupId, LessonCalendar.startOf(today))
        .update();
    lessonCalendar.ensure(today, today);
  }

  static String scheduleText(List<Slot> schedule) {
    Map<String, List<Integer>> groups = new LinkedHashMap<>();
    for (Slot s : schedule) {
      groups
          .computeIfAbsent(s.startTime() + "-" + s.endTime(), k -> new ArrayList<>())
          .add(s.dayOfWeek());
    }
    return groups.entrySet().stream()
        .map(
            e ->
                e.getValue().stream().map(d -> DAY[d]).collect(Collectors.joining("·"))
                    + " "
                    + e.getKey())
        .collect(Collectors.joining(" / "));
  }

  private static String hm(LocalTime t) {
    return t == null ? null : t.toString().substring(0, 5);
  }
}
