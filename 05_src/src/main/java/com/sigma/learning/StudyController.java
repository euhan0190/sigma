package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
 * 오늘 학습 기록과 학생 학습 리포트.
 *
 * <p>출결 체크 화면의 '오늘 학습' 탭에서 학생마다 진도표 항목을 골라 문제집과 진행 상태(진행중·완료)를 남긴다. 날짜별 기록은 {@code study_log}, 항목별
 * 현재 상태는 {@code student_lesson_progress}(가장 최근 기록 기준)에 둔다.
 */
@RestController
@RequestMapping("/api/v1/academy/study")
class StudyController {

  private static final String FEATURE = "LEARNING";
  private static final int MAX_REPORT_DAYS = 400;

  // ------------------------------------------------------------------ 문제집
  record Workbook(UUID id, String name, int sortOrder, boolean active, int uses) {}

  record SaveWorkbook(
      @NotBlank(message = "문제집 이름을 입력하세요") @Size(max = 50) String name,
      Boolean active,
      @Min(0) Integer sortOrder) {}

  // ------------------------------------------------------------------ 오늘 학습
  record DayEntry(UUID lessonId, UUID workbookId, String status, String note) {}

  record SaveEntry(
      @NotNull UUID lessonId,
      UUID workbookId,
      @NotNull @Pattern(regexp = "IN_PROGRESS|DONE") String status,
      @Size(max = 300) String note) {}

  record SaveDay(
      @NotNull LocalDate studiedOn,
      UUID classLessonId,
      @NotNull @Size(max = 200) List<@Valid SaveEntry> entries) {}

  // ------------------------------------------------------------------ 리포트
  record ReportStudent(
      UUID id, String studentNo, String name, String grade, String schoolName, String classes) {}

  record Summary(
      int studyDays,
      int entries,
      int doneInPeriod,
      int inProgressInPeriod,
      int attended,
      int absent,
      int lessons) {}

  record UnitStat(
      UUID unitId,
      String title,
      int total,
      int done,
      int inProgress,
      BigDecimal score,
      boolean retest) {}

  record PlanStat(
      String grade,
      Integer semester,
      String courseName,
      int total,
      int done,
      int inProgress,
      LocalDate lastStudiedOn,
      List<UnitStat> units) {}

  record LogRow(
      LocalDate studiedOn,
      String course,
      String unit,
      String section,
      String content,
      String workbook,
      String status,
      String note) {}

  record WorkbookUse(String name, int count) {}

  record Report(
      ReportStudent student,
      LocalDate from,
      LocalDate to,
      Summary summary,
      List<PlanStat> plans,
      List<LogRow> logs,
      List<WorkbookUse> workbooks) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  StudyController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  // ================================================================== 문제집

  @GetMapping("/workbooks")
  @Transactional(readOnly = true)
  List<Workbook> workbooks() {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select w.id, w.name, w.sort_order, w.active,
                   (select count(*) from study_log s where s.workbook_id = w.id) as uses
              from workbook w order by w.active desc, w.sort_order, w.name
            """)
        .query(
            (rs, i) ->
                new Workbook(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getInt(3),
                    rs.getBoolean(4),
                    rs.getInt(5)))
        .list();
  }

  @PostMapping("/workbooks")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID createWorkbook(@Valid @RequestBody SaveWorkbook r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    String name = r.name().strip();
    if (jdbc.sql("select exists (select 1 from workbook where name = ?)")
        .param(name)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 있는 문제집입니다: " + name);
    }
    return jdbc.sql(
            """
            insert into workbook (tenant_id, name, sort_order)
            values (?, ?, coalesce(?, (select coalesce(max(sort_order), 0) + 1 from workbook)))
            returning id
            """)
        .params(user.tenantId(), name, r.sortOrder())
        .query(UUID.class)
        .single();
  }

  @PutMapping("/workbooks/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void updateWorkbook(@PathVariable UUID id, @Valid @RequestBody SaveWorkbook r) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    String name = r.name().strip();
    if (jdbc.sql("select exists (select 1 from workbook where name = ? and id <> ?)")
        .params(name, id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 있는 문제집입니다: " + name);
    }
    int n =
        jdbc.sql(
                "update workbook set name = ?, active = coalesce(?, active), sort_order = coalesce(?, sort_order) where id = ?")
            .params(name, r.active(), r.sortOrder(), id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "문제집을 찾을 수 없습니다.");
    }
  }

  /** 기록에 쓰인 문제집은 지우지 않고 숨긴다(active=false) */
  @DeleteMapping("/workbooks/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteWorkbook(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    boolean used =
        jdbc.sql("select exists (select 1 from study_log where workbook_id = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    int n =
        used
            ? jdbc.sql("update workbook set active = false where id = ?").param(id).update()
            : jdbc.sql("delete from workbook where id = ?").param(id).update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "문제집을 찾을 수 없습니다.");
    }
  }

  // ================================================================== 오늘 학습

  /** 그 날 학생이 공부한 진도 항목 */
  @GetMapping("/students/{studentId}/day")
  @Transactional(readOnly = true)
  List<DayEntry> day(@PathVariable UUID studentId, @RequestParam LocalDate date) {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            "select lesson_id, workbook_id, status, note from study_log where student_id = ? and studied_on = ?")
        .params(studentId, date)
        .query(
            (rs, i) ->
                new DayEntry(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getString(4)))
        .list();
  }

  /** 그 날의 학습 기록을 통째로 저장한다 (목록에서 빠진 항목은 그 날 기록을 지운다) */
  @PutMapping("/students/{studentId}/day")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void saveDay(@PathVariable UUID studentId, @Valid @RequestBody SaveDay r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    writeDay(user, studentId, r);
  }

  private void writeDay(CurrentUser user, UUID studentId, SaveDay r) {
    if (!jdbc.sql("select exists (select 1 from student where id = ?)")
        .param(studentId)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
    if (r.studiedOn().isAfter(LocalDate.now().plusDays(1))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "앞으로의 날짜에는 학습 기록을 남길 수 없습니다.");
    }
    Set<UUID> touched = new HashSet<>();
    Set<UUID> keep = new HashSet<>();
    for (SaveEntry e : r.entries()) {
      keep.add(e.lessonId());
    }
    jdbc
        .sql("select lesson_id from study_log where student_id = ? and studied_on = ?")
        .params(studentId, r.studiedOn())
        .query(UUID.class)
        .list()
        .stream()
        .filter(id -> !keep.contains(id))
        .forEach(
            id -> {
              jdbc.sql(
                      "delete from study_log where student_id = ? and studied_on = ? and lesson_id = ?")
                  .params(studentId, r.studiedOn(), id)
                  .update();
              touched.add(id);
            });
    for (SaveEntry e : r.entries()) {
      int n =
          jdbc.sql(
                  """
                  insert into study_log (tenant_id, student_id, lesson_id, studied_on, workbook_id, status, note,
                                         class_lesson_id, recorded_by)
                  select ?, ?, l.id, ?, w.id, ?, ?, cl.id, ?
                    from curriculum_lesson l
                    left join workbook w on w.id = ?
                    left join lesson cl on cl.id = ?
                   where l.id = ?
                  on conflict (tenant_id, student_id, lesson_id, studied_on) do update
                     set workbook_id = excluded.workbook_id, status = excluded.status, note = excluded.note,
                         class_lesson_id = coalesce(excluded.class_lesson_id, study_log.class_lesson_id),
                         recorded_by = excluded.recorded_by, updated_at = now()
                  """)
              .params(
                  user.tenantId(),
                  studentId,
                  r.studiedOn(),
                  e.status(),
                  blankToNull(e.note()),
                  user.userId(),
                  e.workbookId(),
                  r.classLessonId(),
                  e.lessonId())
              .update();
      if (n == 0) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "진도 항목을 찾을 수 없습니다.");
      }
      touched.add(e.lessonId());
    }
    for (UUID lessonId : touched) {
      syncProgress(user, studentId, lessonId);
    }
  }

  /** 항목별 현재 상태를 가장 최근 학습 기록으로 맞춘다 (기록이 모두 지워지면 상태도 지운다) */
  private void syncProgress(CurrentUser user, UUID studentId, UUID lessonId) {
    int n =
        jdbc.sql(
                """
                insert into student_lesson_progress (tenant_id, student_id, lesson_id, done_on, status, workbook_id, recorded_by)
                select ?, s.student_id, s.lesson_id, s.studied_on, s.status, s.workbook_id, ?
                  from study_log s where s.student_id = ? and s.lesson_id = ?
                 order by s.studied_on desc limit 1
                on conflict (tenant_id, student_id, lesson_id) do update
                   set done_on = excluded.done_on, status = excluded.status, workbook_id = excluded.workbook_id
                """)
            .params(user.tenantId(), user.userId(), studentId, lessonId)
            .update();
    if (n == 0) {
      jdbc.sql("delete from student_lesson_progress where student_id = ? and lesson_id = ?")
          .params(studentId, lessonId)
          .update();
    }
  }

  // ================================================================== 출결 등록 앱 (키오스크): 하원 전 오늘 학습
  // 등록

  record KioskStudent(UUID id, String studentNo, String name, String grade) {}

  record KioskPlan(String grade, Integer semester, String label) {}

  record KioskLesson(UUID id, String section, String content, String kind) {}

  record KioskUnit(UUID id, String title, List<KioskLesson> lessons) {}

  record KioskProgress(UUID lessonId, String status, UUID workbookId, LocalDate doneOn) {}

  record KioskOption(UUID id, String name) {}

  record KioskView(
      KioskStudent student,
      List<KioskPlan> plans,
      String grade,
      Integer semester,
      List<KioskUnit> units,
      List<KioskProgress> progress,
      List<DayEntry> today,
      List<KioskOption> workbooks) {}

  record KioskSave(
      @NotBlank @Pattern(regexp = "^\\d{1,10}$", message = "학생 번호는 숫자입니다") String studentNo,
      @NotNull @Size(max = 200) List<@Valid SaveEntry> entries) {}

  /**
   * 학생 번호로 오늘 학습 등록 화면을 연다. 진도표는 학생 학년의 이번 학기(3~7월 1학기, 그 밖 2학기)가 기본이고, grade·semester 로 다른 진도표를 고를
   * 수 있다. 이전에 기록한 항목은 progress 로 함께 준다.
   */
  @GetMapping("/kiosk")
  @Transactional(readOnly = true)
  KioskView kiosk(
      @RequestParam String studentNo,
      @RequestParam(required = false) String grade,
      @RequestParam(required = false) Integer semester) {
    guard.read(Permission.CHECKIN_OPERATE);
    KioskStudent student = kioskStudent(studentNo);
    List<KioskPlan> plans =
        jdbc.sql(
                """
                select u.grade, u.semester,
                       coalesce(max(u.course_name), u.grade || coalesce(' ' || u.semester || '학기', ''))
                  from curriculum_unit u
                 where exists (select 1 from curriculum_lesson l where l.unit_id = u.id)
                 group by u.grade, u.semester
                 order by array_position(?::text[], u.grade) nulls last, u.semester nulls first
                """)
            .param(WorksheetStore.GRADES.toArray(String[]::new))
            .query(
                (rs, i) ->
                    new KioskPlan(rs.getString(1), rs.getObject(2, Integer.class), rs.getString(3)))
            .list();
    KioskPlan chosen = null;
    if (grade != null) {
      chosen =
          plans.stream()
              .filter(p -> p.grade().equals(grade) && Objects.equals(p.semester(), semester))
              .findFirst()
              .orElse(null);
    }
    if (chosen == null) {
      int month = today().getMonthValue();
      Integer current = month >= 3 && month <= 7 ? 1 : 2;
      chosen =
          plans.stream()
              .filter(p -> p.grade().equals(student.grade()) && current.equals(p.semester()))
              .findFirst()
              .or(() -> plans.stream().filter(p -> p.grade().equals(student.grade())).findFirst())
              .or(() -> plans.stream().findFirst())
              .orElse(null);
    }
    List<KioskUnit> units = List.of();
    if (chosen != null) {
      Map<UUID, List<KioskLesson>> lessons = new LinkedHashMap<>();
      Map<UUID, String> titles = new LinkedHashMap<>();
      jdbc.sql(
              """
              select u.id, u.title, l.id, l.section, l.content, l.kind
                from curriculum_unit u join curriculum_lesson l on l.unit_id = u.id
               where u.grade = ? and u.semester is not distinct from ?::smallint
               order by u.sort_order, u.title, l.sort_order, l.created_at
              """)
          .params(chosen.grade(), chosen.semester())
          .query(
              (rs, i) -> {
                UUID unitId = rs.getObject(1, UUID.class);
                titles.putIfAbsent(unitId, rs.getString(2));
                lessons
                    .computeIfAbsent(unitId, k -> new ArrayList<>())
                    .add(
                        new KioskLesson(
                            rs.getObject(3, UUID.class),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getString(6)));
                return unitId;
              })
          .list();
      units =
          titles.entrySet().stream()
              .map(e -> new KioskUnit(e.getKey(), e.getValue(), lessons.get(e.getKey())))
              .toList();
    }
    List<KioskProgress> progress =
        jdbc.sql(
                "select lesson_id, status, workbook_id, done_on from student_lesson_progress where student_id = ?")
            .param(student.id())
            .query(
                (rs, i) ->
                    new KioskProgress(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getObject(3, UUID.class),
                        rs.getObject(4, LocalDate.class)))
            .list();
    List<KioskOption> books =
        jdbc.sql("select id, name from workbook where active order by sort_order, name")
            .query((rs, i) -> new KioskOption(rs.getObject(1, UUID.class), rs.getString(2)))
            .list();
    return new KioskView(
        student,
        plans,
        chosen == null ? null : chosen.grade(),
        chosen == null ? null : chosen.semester(),
        units,
        progress,
        dayOf(student.id(), today()),
        books);
  }

  /** 오늘 학습 저장 (키오스크). 오늘 기록을 통째로 바꾼다 */
  @PutMapping("/kiosk")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void kioskSave(@Valid @RequestBody KioskSave r) {
    CurrentUser user = guard.write(Permission.CHECKIN_OPERATE, FEATURE);
    KioskStudent student = kioskStudent(r.studentNo());
    writeDay(user, student.id(), new SaveDay(today(), null, r.entries()));
  }

  private static LocalDate today() {
    return LocalDate.now(ZoneId.of("Asia/Seoul"));
  }

  private KioskStudent kioskStudent(String studentNo) {
    return jdbc.sql(
            "select id, student_no, name, grade from student where student_no = ? and status = 'ENROLLED'")
        .param(studentNo.strip())
        .query(
            (rs, i) ->
                new KioskStudent(
                    rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
  }

  private List<DayEntry> dayOf(UUID studentId, LocalDate date) {
    return jdbc.sql(
            "select lesson_id, workbook_id, status, note from study_log where student_id = ? and studied_on = ?")
        .params(studentId, date)
        .query(
            (rs, i) ->
                new DayEntry(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getString(4)))
        .list();
  }

  // ================================================================== 학생 학습 리포트

  @GetMapping("/report")
  @Transactional(readOnly = true)
  Report report(
      @RequestParam UUID studentId,
      @RequestParam UUID subjectId,
      @RequestParam LocalDate from,
      @RequestParam LocalDate to) {
    guard.read(Permission.LEARNING_READ);
    if (to.isBefore(from) || from.plusDays(MAX_REPORT_DAYS).isBefore(to)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "기간이 올바르지 않습니다.");
    }
    ReportStudent student =
        jdbc.sql(
                """
                select s.id, s.student_no, s.name, s.grade, s.school_name,
                       (select string_agg(cg.name, ', ' order by cg.name) from enrollment e
                          join class_group cg on cg.id = e.class_group_id
                         where e.student_id = s.id and e.end_date is null)
                  from student s where s.id = ?
                """)
            .param(studentId)
            .query(
                (rs, i) ->
                    new ReportStudent(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));

    Summary summary =
        jdbc.sql(
                """
                select (select count(distinct studied_on) from study_log where student_id = :s and studied_on between :f and :t),
                       (select count(*) from study_log where student_id = :s and studied_on between :f and :t),
                       (select count(*) from study_log where student_id = :s and studied_on between :f and :t and status = 'DONE'),
                       (select count(*) from study_log where student_id = :s and studied_on between :f and :t and status = 'IN_PROGRESS'),
                       (select count(*) from attendance a join lesson l on l.id = a.lesson_id
                         where a.student_id = :s and (l.starts_at at time zone 'Asia/Seoul')::date between :f and :t
                           and a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')),
                       (select count(*) from attendance a join lesson l on l.id = a.lesson_id
                         where a.student_id = :s and (l.starts_at at time zone 'Asia/Seoul')::date between :f and :t
                           and a.status = 'ABSENT'),
                       (select count(*) from attendance a join lesson l on l.id = a.lesson_id
                         where a.student_id = :s and (l.starts_at at time zone 'Asia/Seoul')::date between :f and :t)
                """)
            .param("s", studentId)
            .param("f", from)
            .param("t", to)
            .query(
                (rs, i) ->
                    new Summary(
                        rs.getInt(1),
                        rs.getInt(2),
                        rs.getInt(3),
                        rs.getInt(4),
                        rs.getInt(5),
                        rs.getInt(6),
                        rs.getInt(7)))
            .single();

    // 진도표별·대단원별 현황: 학생이 기록을 남긴 진도표 + 학생 학년의 진도표
    record UnitRow(
        String grade, Integer semester, String courseName, UnitStat unit, LocalDate last) {}
    List<UnitRow> rows =
        jdbc.sql(
                """
                select u.grade, u.semester, u.course_name, u.id, u.title,
                       count(l.id) as total,
                       count(p.id) filter (where p.status = 'DONE') as done,
                       count(p.id) filter (where p.status = 'IN_PROGRESS') as in_progress,
                       max(p.done_on) as last,
                       sc.score, coalesce(sc.retest, false) as retest
                  from curriculum_unit u
                  left join curriculum_lesson l on l.unit_id = u.id
                  left join student_lesson_progress p on p.lesson_id = l.id and p.student_id = :s
                  left join student_unit_score sc on sc.unit_id = u.id and sc.student_id = :s
                 where u.subject_id = :subject
                   and (u.grade = (select grade from student where id = :s)
                        or exists (select 1 from curriculum_unit u2
                                     join curriculum_lesson l2 on l2.unit_id = u2.id
                                     join student_lesson_progress p2 on p2.lesson_id = l2.id and p2.student_id = :s
                                    where u2.subject_id = u.subject_id and u2.grade = u.grade
                                      and u2.semester is not distinct from u.semester)
                        or sc.id is not null)
                 group by u.grade, u.semester, u.course_name, u.id, u.title, u.sort_order, sc.score, sc.retest
                 order by array_position(:grades::text[], u.grade), u.semester nulls first, u.sort_order
                """)
            .param("s", studentId)
            .param("subject", subjectId)
            .param("grades", WorksheetStore.GRADES.toArray(String[]::new))
            .query(
                (rs, i) ->
                    new UnitRow(
                        rs.getString(1),
                        rs.getObject(2, Integer.class),
                        rs.getString(3),
                        new UnitStat(
                            rs.getObject(4, UUID.class),
                            rs.getString(5),
                            rs.getInt(6),
                            rs.getInt(7),
                            rs.getInt(8),
                            rs.getBigDecimal(10),
                            rs.getBoolean(11)),
                        rs.getObject(9, LocalDate.class)))
            .list();
    Map<String, List<UnitRow>> byPlan = new LinkedHashMap<>();
    for (UnitRow r : rows) {
      byPlan.computeIfAbsent(r.grade() + "|" + r.semester(), k -> new ArrayList<>()).add(r);
    }
    List<PlanStat> plans =
        byPlan.values().stream()
            .map(
                list -> {
                  UnitRow head = list.getFirst();
                  return new PlanStat(
                      head.grade(),
                      head.semester(),
                      list.stream()
                          .map(UnitRow::courseName)
                          .filter(c -> c != null)
                          .findFirst()
                          .orElse(null),
                      list.stream().mapToInt(r -> r.unit().total()).sum(),
                      list.stream().mapToInt(r -> r.unit().done()).sum(),
                      list.stream().mapToInt(r -> r.unit().inProgress()).sum(),
                      list.stream()
                          .map(UnitRow::last)
                          .filter(d -> d != null)
                          .max(LocalDate::compareTo)
                          .orElse(null),
                      list.stream().map(UnitRow::unit).toList());
                })
            .toList();

    List<LogRow> logs =
        jdbc.sql(
                """
                select s.studied_on, coalesce(u.course_name, u.grade || coalesce(' ' || u.semester || '학기', '')),
                       u.title, l.section, l.content, w.name, s.status, s.note
                  from study_log s
                  join curriculum_lesson l on l.id = s.lesson_id
                  join curriculum_unit u on u.id = l.unit_id
                  left join workbook w on w.id = s.workbook_id
                 where s.student_id = ? and u.subject_id = ? and s.studied_on between ? and ?
                 order by s.studied_on desc, u.sort_order, l.sort_order
                 limit 500
                """)
            .params(studentId, subjectId, from, to)
            .query(
                (rs, i) ->
                    new LogRow(
                        rs.getObject(1, LocalDate.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        rs.getString(8)))
            .list();
    List<WorkbookUse> workbooks =
        jdbc.sql(
                """
                select coalesce(w.name, '(선택 안 함)'), count(*) from study_log s
                  left join workbook w on w.id = s.workbook_id
                 where s.student_id = ? and s.studied_on between ? and ?
                 group by w.name order by count(*) desc
                """)
            .params(studentId, from, to)
            .query((rs, i) -> new WorkbookUse(rs.getString(1), rs.getInt(2)))
            .list();
    return new Report(student, from, to, summary, plans, logs, workbooks);
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
