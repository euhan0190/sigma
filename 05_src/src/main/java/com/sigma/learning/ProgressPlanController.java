package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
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
 * 학년별 진도표와 학생별 진도·단원평가.
 *
 * <p>진도표 하나 = 과목 × 학년 × 학기 (엑셀 '학년별진도표'의 시트 하나). 대단원은 {@code curriculum_unit}, 그 아래 한 줄(중단원 ·
 * 학습내용)은 {@code curriculum_lesson}이다. 엑셀 가져오기는 대단원을 이름으로, 진도 항목을 (중단원, 학습내용, 같은 내용의 순번)으로 맞춰 기존 진도
 * 기록이 지워지지 않게 합친다.
 */
@RestController
@RequestMapping("/api/v1/academy/progress")
class ProgressPlanController {

  private static final String FEATURE = "LEARNING";
  private static final int MAX_UNITS = 40;
  private static final int MAX_LESSONS = 400;

  // ------------------------------------------------------------------ 응답
  record PlanSummary(
      UUID subjectId,
      String subjectName,
      String grade,
      Integer semester,
      String courseName,
      int units,
      int lessons) {}

  record Lesson(UUID id, UUID unitId, int sortOrder, String section, String content, String kind) {}

  record Unit(
      UUID id,
      int sortOrder,
      String title,
      String description,
      String courseName,
      List<Lesson> lessons) {}

  record Plan(
      UUID subjectId, String grade, Integer semester, String courseName, List<Unit> units) {}

  /** 진도 항목의 현재 상태. status: IN_PROGRESS 진행중 · DONE 완료 */
  record LessonDone(UUID lessonId, LocalDate doneOn, String note, String status, UUID workbookId) {}

  record UnitScore(
      UUID unitId, BigDecimal score, boolean retest, LocalDate testedOn, String note) {}

  record StudentProgress(
      UUID studentId, String name, String grade, List<LessonDone> done, List<UnitScore> scores) {}

  record OverviewRow(
      UUID studentId,
      String name,
      String grade,
      String status,
      String planGrade,
      Integer planSemester,
      String courseName,
      int done,
      int total,
      String lastContent,
      String lastUnit,
      LocalDate lastDoneOn,
      BigDecimal averageScore,
      int retests) {}

  record ScoreStudent(UUID id, String name, String grade, String status) {}

  record ScoreUnit(UUID id, Integer semester, int sortOrder, String title) {}

  record ScoreCell(UUID studentId, UUID unitId, BigDecimal score, boolean retest, String note) {}

  record CourseNote(UUID studentId, String achievement, String note) {}

  record ScoreSheet(
      UUID subjectId,
      String grade,
      List<ScoreUnit> units,
      List<ScoreStudent> students,
      List<ScoreCell> scores,
      List<CourseNote> notes) {}

  record ImportResult(
      int unitsCreated,
      int unitsUpdated,
      int unitsRemoved,
      int lessonsCreated,
      int lessonsKept,
      int lessonsRemoved) {}

  // ------------------------------------------------------------------ 요청
  record ImportLesson(
      @Size(max = 100) String section,
      @NotBlank(message = "학습내용이 비어 있습니다") @Size(max = 300) String content,
      @Pattern(regexp = "CONCEPT|PRACTICE|REVIEW|PRINT|TEST") String kind) {}

  record ImportUnit(
      @NotBlank(message = "대단원 이름이 비어 있습니다") @Size(max = 100) String title,
      @NotNull @Size(max = MAX_LESSONS) List<@Valid ImportLesson> lessons) {}

  record ImportPlan(
      @NotNull(message = "과목을 선택하세요") UUID subjectId,
      @NotBlank(message = "학년을 선택하세요") String grade,
      @Min(1) @Max(2) Integer semester,
      @Size(max = 50) String courseName,
      boolean removeMissing,
      @NotEmpty(message = "대단원이 없습니다") @Size(max = MAX_UNITS) List<@Valid ImportUnit> units) {}

  record SaveLesson(
      @Size(max = 100) String section,
      @NotBlank(message = "학습내용을 입력하세요") @Size(max = 300) String content,
      @Pattern(regexp = "CONCEPT|PRACTICE|REVIEW|PRINT|TEST") String kind) {}

  record Reorder(@NotEmpty List<UUID> ids) {}

  record MarkLessons(
      @NotEmpty @Size(max = MAX_LESSONS) List<UUID> lessonIds,
      boolean done,
      LocalDate doneOn,
      @Size(max = 300) String note) {}

  record SaveScore(
      @NotNull UUID studentId,
      @NotNull UUID unitId,
      @DecimalMin("0") @DecimalMax("100") BigDecimal score,
      boolean retest,
      LocalDate testedOn,
      @Size(max = 300) String note) {}

  record SaveNote(
      @NotNull UUID studentId,
      @Pattern(regexp = "A|B|C|D|E") String achievement,
      @Size(max = 500) String note) {}

  record SaveNotes(
      @NotNull UUID subjectId,
      @NotBlank String grade,
      @NotNull @Size(max = 200) List<@Valid SaveNote> notes) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  ProgressPlanController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  // ================================================================== 진도표

  /** 진도표 목록 (과목 × 학년 × 학기) */
  @GetMapping("/plans")
  @Transactional(readOnly = true)
  List<PlanSummary> plans(@RequestParam(required = false) UUID subjectId) {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select u.subject_id, s.name, u.grade, u.semester, max(u.course_name),
                   count(distinct u.id), count(l.id)
              from curriculum_unit u join subject s on s.id = u.subject_id
              left join curriculum_lesson l on l.unit_id = u.id
             where (?::uuid is null or u.subject_id = ?)
             group by u.subject_id, s.name, s.sort_order, u.grade, u.semester
             order by s.sort_order, s.name, array_position(?::text[], u.grade) nulls last, u.semester nulls first
            """)
        .params(subjectId, subjectId, WorksheetStore.GRADES.toArray(String[]::new))
        .query(
            (rs, i) ->
                new PlanSummary(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getObject(4, Integer.class),
                    rs.getString(5),
                    rs.getInt(6),
                    rs.getInt(7)))
        .list();
  }

  /** 진도표 한 장: 대단원과 진도 항목 */
  @GetMapping("/plan")
  @Transactional(readOnly = true)
  Plan plan(
      @RequestParam UUID subjectId,
      @RequestParam String grade,
      @RequestParam(required = false) Integer semester) {
    guard.read(Permission.LEARNING_READ);
    return loadPlan(subjectId, grade, semester);
  }

  /** 엑셀 진도표 한 시트를 가져온다. 기존 대단원·진도 항목은 이름으로 맞춰 유지한다 */
  @PutMapping("/plan")
  @Transactional
  ImportResult importPlan(@Valid @RequestBody ImportPlan r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireGrade(r.grade());
    requireSubject(r.subjectId());
    String courseName = blankToNull(r.courseName());
    Map<String, UUID> existingUnits = new LinkedHashMap<>();
    jdbc.sql(
            """
            select id, title from curriculum_unit
             where subject_id = ? and grade = ? and semester is not distinct from ?::smallint
             order by sort_order
            """)
        .params(r.subjectId(), r.grade(), r.semester())
        .query(
            (rs, i) -> existingUnits.putIfAbsent(key(rs.getString(2)), rs.getObject(1, UUID.class)))
        .list();
    int unitsCreated = 0;
    int unitsUpdated = 0;
    int lessonsCreated = 0;
    int lessonsKept = 0;
    int lessonsRemoved = 0;
    Set<UUID> keptUnits = new HashSet<>();
    int unitOrder = 0;
    for (ImportUnit unit : r.units()) {
      unitOrder++;
      String title = unit.title().strip();
      UUID unitId = existingUnits.get(key(title));
      if (unitId != null && keptUnits.contains(unitId)) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "대단원 이름이 중복됩니다: " + title);
      }
      if (unitId == null) {
        unitId =
            jdbc.sql(
                    """
                    insert into curriculum_unit (tenant_id, subject_id, grade, semester, course_name, sort_order, title)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """)
                .params(
                    user.tenantId(),
                    r.subjectId(),
                    r.grade(),
                    r.semester(),
                    courseName,
                    unitOrder,
                    title)
                .query(UUID.class)
                .single();
        unitsCreated++;
      } else {
        jdbc.sql(
                "update curriculum_unit set sort_order = ?, title = ?, course_name = coalesce(?, course_name), updated_at = now() where id = ?")
            .params(unitOrder, title, courseName, unitId)
            .update();
        unitsUpdated++;
      }
      keptUnits.add(unitId);

      // 진도 항목: (중단원, 학습내용, 같은 내용 안에서의 순번)으로 맞춘다 — '교과서 익힘책 유형'처럼 같은 줄이 여러 번 나온다
      Map<String, List<UUID>> existingLessons = new HashMap<>();
      jdbc.sql(
              "select id, section, content from curriculum_lesson where unit_id = ? order by sort_order, created_at")
          .param(unitId)
          .query(
              (rs, i) ->
                  existingLessons
                      .computeIfAbsent(
                          key(rs.getString(2)) + "|" + key(rs.getString(3)), k -> new ArrayList<>())
                      .add(rs.getObject(1, UUID.class)))
          .list();
      Set<UUID> keptLessons = new HashSet<>();
      int order = 0;
      for (ImportLesson lesson : unit.lessons()) {
        order++;
        String section = blankToNull(lesson.section());
        String content = lesson.content().strip();
        String kind = lesson.kind() != null ? lesson.kind() : guessKind(content);
        List<UUID> candidates = existingLessons.get(key(section) + "|" + key(content));
        UUID lessonId =
            candidates == null || candidates.isEmpty() ? null : candidates.removeFirst();
        if (lessonId == null) {
          jdbc.sql(
                  """
                  insert into curriculum_lesson (tenant_id, unit_id, sort_order, section, content, kind)
                  values (?, ?, ?, ?, ?, ?)
                  """)
              .params(user.tenantId(), unitId, order, section, content, kind)
              .update();
          lessonsCreated++;
        } else {
          jdbc.sql(
                  "update curriculum_lesson set sort_order = ?, section = ?, content = ?, kind = ?, updated_at = now() where id = ?")
              .params(order, section, content, kind, lessonId)
              .update();
          keptLessons.add(lessonId);
          lessonsKept++;
        }
      }
      for (List<UUID> rest : existingLessons.values()) {
        for (UUID id : rest) {
          if (!keptLessons.contains(id)) {
            lessonsRemoved +=
                jdbc.sql("delete from curriculum_lesson where id = ?").param(id).update();
          }
        }
      }
    }
    int unitsRemoved = 0;
    if (r.removeMissing()) {
      for (UUID id : existingUnits.values()) {
        if (!keptUnits.contains(id)) {
          unitsRemoved += jdbc.sql("delete from curriculum_unit where id = ?").param(id).update();
        }
      }
    }
    return new ImportResult(
        unitsCreated, unitsUpdated, unitsRemoved, lessonsCreated, lessonsKept, lessonsRemoved);
  }

  @PostMapping("/units/{unitId}/lessons")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID addLesson(@PathVariable UUID unitId, @Valid @RequestBody SaveLesson r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireUnit(unitId);
    String content = r.content().strip();
    return jdbc.sql(
            """
            insert into curriculum_lesson (tenant_id, unit_id, sort_order, section, content, kind)
            values (?, ?, (select coalesce(max(sort_order), 0) + 1 from curriculum_lesson where unit_id = ?), ?, ?, ?)
            returning id
            """)
        .params(
            user.tenantId(),
            unitId,
            unitId,
            blankToNull(r.section()),
            content,
            r.kind() != null ? r.kind() : guessKind(content))
        .query(UUID.class)
        .single();
  }

  @PutMapping("/lessons/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void updateLesson(@PathVariable UUID id, @Valid @RequestBody SaveLesson r) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    String content = r.content().strip();
    int n =
        jdbc.sql(
                "update curriculum_lesson set section = ?, content = ?, kind = ?, updated_at = now() where id = ?")
            .params(
                blankToNull(r.section()),
                content,
                r.kind() != null ? r.kind() : guessKind(content),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "진도 항목을 찾을 수 없습니다.");
    }
  }

  @DeleteMapping("/lessons/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteLesson(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    if (jdbc.sql("delete from curriculum_lesson where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "진도 항목을 찾을 수 없습니다.");
    }
  }

  /** 대단원 안의 진도 항목 순서를 통째로 바꾼다 */
  @PutMapping("/units/{unitId}/lessons/order")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reorderLessons(@PathVariable UUID unitId, @Valid @RequestBody Reorder r) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireUnit(unitId);
    int order = 0;
    for (UUID id : r.ids()) {
      jdbc.sql("update curriculum_lesson set sort_order = ? where id = ? and unit_id = ?")
          .params(++order, id, unitId)
          .update();
    }
  }

  // ================================================================== 학생별 진도

  /** 학생별 진도 현황: 학생마다 지금 나가는 진도표(가장 최근 기록 기준)와 진척도 */
  @GetMapping("/overview")
  @Transactional(readOnly = true)
  List<OverviewRow> overview(
      @RequestParam UUID subjectId, @RequestParam(defaultValue = "false") boolean includeInactive) {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            with last as (
              select distinct on (p.student_id) p.student_id, p.done_on, l.content, u.title, u.grade, u.semester,
                     u.course_name
                from student_lesson_progress p
                join curriculum_lesson l on l.id = p.lesson_id
                join curriculum_unit u on u.id = l.unit_id
               where u.subject_id = ?
               order by p.student_id, p.done_on desc, p.created_at desc
            ), totals as (
              select u.grade, u.semester, count(l.id) as total
                from curriculum_unit u join curriculum_lesson l on l.unit_id = u.id
               where u.subject_id = ?
               group by u.grade, u.semester
            ), done as (
              select p.student_id, u.grade, u.semester, count(*) filter (where p.status = 'DONE') as done
                from student_lesson_progress p
                join curriculum_lesson l on l.id = p.lesson_id
                join curriculum_unit u on u.id = l.unit_id
               where u.subject_id = ?
               group by p.student_id, u.grade, u.semester
            ), score as (
              select sc.student_id, avg(sc.score) as avg, count(*) filter (where sc.retest) as retests
                from student_unit_score sc join curriculum_unit u on u.id = sc.unit_id
               where u.subject_id = ?
               group by sc.student_id
            )
            select s.id, s.name, s.grade, s.status, last.grade, last.semester, last.course_name,
                   coalesce(done.done, 0), coalesce(totals.total, 0), last.content, last.title, last.done_on,
                   round(score.avg, 1), coalesce(score.retests, 0)
              from student s
              left join last on last.student_id = s.id
              left join totals on totals.grade = last.grade and totals.semester is not distinct from last.semester
              left join done on done.student_id = s.id and done.grade = last.grade
                            and done.semester is not distinct from last.semester
              left join score on score.student_id = s.id
             where (? or s.status = 'ENROLLED')
             order by array_position(?::text[], s.grade) nulls last, s.name
            """)
        .params(
            subjectId,
            subjectId,
            subjectId,
            subjectId,
            includeInactive,
            WorksheetStore.GRADES.toArray(String[]::new))
        .query(
            (rs, i) ->
                new OverviewRow(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getObject(6, Integer.class),
                    rs.getString(7),
                    rs.getInt(8),
                    rs.getInt(9),
                    rs.getString(10),
                    rs.getString(11),
                    rs.getObject(12, LocalDate.class),
                    rs.getBigDecimal(13),
                    rs.getInt(14)))
        .list();
  }

  /** 한 학생의 진도 기록과 단원평가 (과목 전체) */
  @GetMapping("/students/{studentId}")
  @Transactional(readOnly = true)
  StudentProgress student(@PathVariable UUID studentId, @RequestParam UUID subjectId) {
    guard.read(Permission.LEARNING_READ);
    var head =
        jdbc.sql("select name, grade from student where id = ?")
            .param(studentId)
            .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    List<LessonDone> done =
        jdbc.sql(
                """
                select p.lesson_id, p.done_on, p.note, p.status, p.workbook_id from student_lesson_progress p
                  join curriculum_lesson l on l.id = p.lesson_id join curriculum_unit u on u.id = l.unit_id
                 where p.student_id = ? and u.subject_id = ?
                """)
            .params(studentId, subjectId)
            .query(
                (rs, i) ->
                    new LessonDone(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, LocalDate.class),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getObject(5, UUID.class)))
            .list();
    List<UnitScore> scores =
        jdbc.sql(
                """
                select sc.unit_id, sc.score, sc.retest, sc.tested_on, sc.note from student_unit_score sc
                  join curriculum_unit u on u.id = sc.unit_id
                 where sc.student_id = ? and u.subject_id = ?
                """)
            .params(studentId, subjectId)
            .query(
                (rs, i) ->
                    new UnitScore(
                        rs.getObject(1, UUID.class),
                        rs.getBigDecimal(2),
                        rs.getBoolean(3),
                        rs.getObject(4, LocalDate.class),
                        rs.getString(5)))
            .list();
    return new StudentProgress(studentId, head[0], head[1], done, scores);
  }

  /** 진도 항목을 끝냄/안 끝냄으로 표시한다 (여러 개 한꺼번에) */
  @PutMapping("/students/{studentId}/lessons")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void markLessons(@PathVariable UUID studentId, @Valid @RequestBody MarkLessons r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireStudent(studentId);
    if (!r.done()) {
      jdbc.sql("delete from student_lesson_progress where student_id = ? and lesson_id = any(?)")
          .params(studentId, r.lessonIds().toArray(UUID[]::new))
          .update();
      return;
    }
    LocalDate doneOn = r.doneOn() != null ? r.doneOn() : LocalDate.now();
    for (UUID lessonId : r.lessonIds()) {
      int n =
          jdbc.sql(
                  """
                  insert into student_lesson_progress (tenant_id, student_id, lesson_id, done_on, note, recorded_by)
                  select ?, ?, l.id, ?, ?, ? from curriculum_lesson l where l.id = ?
                  on conflict (tenant_id, student_id, lesson_id)
                  do update set done_on = excluded.done_on, status = 'DONE',
                                note = coalesce(excluded.note, student_lesson_progress.note)
                  """)
              .params(
                  user.tenantId(),
                  studentId,
                  doneOn,
                  blankToNull(r.note()),
                  user.userId(),
                  lessonId)
              .update();
      if (n == 0) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "진도 항목을 찾을 수 없습니다.");
      }
    }
  }

  // ================================================================== 단원평가 성적표

  /** 학년 하나의 단원평가 성적표 (엑셀 '학생별 단원평가 성적표'의 시트 하나) */
  @GetMapping("/scores")
  @Transactional(readOnly = true)
  ScoreSheet scores(@RequestParam UUID subjectId, @RequestParam String grade) {
    guard.read(Permission.LEARNING_READ);
    requireGrade(grade);
    List<ScoreUnit> units =
        jdbc.sql(
                """
                select id, semester, sort_order, title from curriculum_unit
                 where subject_id = ? and grade = ? order by semester nulls first, sort_order, title
                """)
            .params(subjectId, grade)
            .query(
                (rs, i) ->
                    new ScoreUnit(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, Integer.class),
                        rs.getInt(3),
                        rs.getString(4)))
            .list();
    // 이 학년 재원생 + 이 학년 단원에 점수·평가가 있는 학생 (선행·복습 학생)
    List<ScoreStudent> students =
        jdbc.sql(
                """
                select s.id, s.name, s.grade, s.status from student s
                 where (s.grade = ? and s.status = 'ENROLLED')
                    or exists (select 1 from student_unit_score sc join curriculum_unit u on u.id = sc.unit_id
                                where sc.student_id = s.id and u.subject_id = ? and u.grade = ?)
                    or exists (select 1 from student_course_note n
                                where n.student_id = s.id and n.subject_id = ? and n.grade = ?)
                 order by (s.grade = ?) desc, array_position(?::text[], s.grade) nulls last, s.name
                """)
            .params(
                grade,
                subjectId,
                grade,
                subjectId,
                grade,
                grade,
                WorksheetStore.GRADES.toArray(String[]::new))
            .query(
                (rs, i) ->
                    new ScoreStudent(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4)))
            .list();
    List<ScoreCell> cells =
        jdbc.sql(
                """
                select sc.student_id, sc.unit_id, sc.score, sc.retest, sc.note from student_unit_score sc
                  join curriculum_unit u on u.id = sc.unit_id where u.subject_id = ? and u.grade = ?
                """)
            .params(subjectId, grade)
            .query(
                (rs, i) ->
                    new ScoreCell(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getBigDecimal(3),
                        rs.getBoolean(4),
                        rs.getString(5)))
            .list();
    List<CourseNote> notes =
        jdbc.sql(
                "select student_id, achievement, note from student_course_note where subject_id = ? and grade = ?")
            .params(subjectId, grade)
            .query(
                (rs, i) ->
                    new CourseNote(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
            .list();
    return new ScoreSheet(subjectId, grade, units, students, cells, notes);
  }

  /** 단원평가 점수를 여러 칸 한꺼번에 저장한다. 점수도 재시도 없으면 그 칸을 지운다 */
  @PutMapping("/scores")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void saveScores(@RequestBody @NotNull @Size(max = 2000) List<@Valid SaveScore> rows) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    for (SaveScore r : rows) {
      if (r.score() == null && !r.retest()) {
        jdbc.sql("delete from student_unit_score where student_id = ? and unit_id = ?")
            .params(r.studentId(), r.unitId())
            .update();
        continue;
      }
      int n =
          jdbc.sql(
                  """
                  insert into student_unit_score (tenant_id, student_id, unit_id, score, retest, tested_on, note, updated_by)
                  select ?, s.id, u.id, ?, ?, ?, ?, ? from student s, curriculum_unit u where s.id = ? and u.id = ?
                  on conflict (tenant_id, student_id, unit_id) do update
                     set score = excluded.score, retest = excluded.retest,
                         tested_on = coalesce(excluded.tested_on, student_unit_score.tested_on),
                         note = excluded.note, updated_by = excluded.updated_by, updated_at = now()
                  """)
              .params(
                  user.tenantId(),
                  r.score(),
                  r.retest(),
                  r.testedOn(),
                  blankToNull(r.note()),
                  user.userId(),
                  r.studentId(),
                  r.unitId())
              .update();
      if (n == 0) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "학생 또는 단원을 찾을 수 없습니다.");
      }
    }
  }

  /** 성취도평가·특이사항 저장 (둘 다 비면 지운다) */
  @PutMapping("/notes")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void saveNotes(@Valid @RequestBody SaveNotes r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireGrade(r.grade());
    requireSubject(r.subjectId());
    for (SaveNote n : r.notes()) {
      String achievement = blankToNull(n.achievement());
      String note = blankToNull(n.note());
      if (achievement == null && note == null) {
        jdbc.sql(
                "delete from student_course_note where student_id = ? and subject_id = ? and grade = ?")
            .params(n.studentId(), r.subjectId(), r.grade())
            .update();
        continue;
      }
      int rows =
          jdbc.sql(
                  """
                  insert into student_course_note (tenant_id, student_id, subject_id, grade, achievement, note, updated_by)
                  select ?, s.id, ?, ?, ?, ?, ? from student s where s.id = ?
                  on conflict (tenant_id, student_id, subject_id, grade) do update
                     set achievement = excluded.achievement, note = excluded.note,
                         updated_by = excluded.updated_by, updated_at = now()
                  """)
              .params(
                  user.tenantId(),
                  r.subjectId(),
                  r.grade(),
                  achievement,
                  note,
                  user.userId(),
                  n.studentId())
              .update();
      if (rows == 0) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
      }
    }
  }

  // ================================================================== 내부

  private Plan loadPlan(UUID subjectId, String grade, Integer semester) {
    Map<UUID, List<Lesson>> lessons = new HashMap<>();
    jdbc.sql(
            """
            select l.id, l.unit_id, l.sort_order, l.section, l.content, l.kind
              from curriculum_lesson l join curriculum_unit u on u.id = l.unit_id
             where u.subject_id = ? and u.grade = ? and u.semester is not distinct from ?::smallint
             order by l.sort_order, l.created_at
            """)
        .params(subjectId, grade, semester)
        .query(
            (rs, i) -> {
              Lesson l =
                  new Lesson(
                      rs.getObject(1, UUID.class),
                      rs.getObject(2, UUID.class),
                      rs.getInt(3),
                      rs.getString(4),
                      rs.getString(5),
                      rs.getString(6));
              lessons.computeIfAbsent(l.unitId(), k -> new ArrayList<>()).add(l);
              return l;
            })
        .list();
    List<Unit> units =
        jdbc.sql(
                """
                select id, sort_order, title, description, course_name from curriculum_unit
                 where subject_id = ? and grade = ? and semester is not distinct from ?::smallint
                 order by sort_order, title
                """)
            .params(subjectId, grade, semester)
            .query(
                (rs, i) -> {
                  UUID id = rs.getObject(1, UUID.class);
                  return new Unit(
                      id,
                      rs.getInt(2),
                      rs.getString(3),
                      rs.getString(4),
                      rs.getString(5),
                      lessons.getOrDefault(id, List.of()));
                })
            .list();
    String courseName =
        units.stream().map(Unit::courseName).filter(c -> c != null).findFirst().orElse(null);
    return new Plan(subjectId, grade, semester, courseName, units);
  }

  /** 엑셀 진도표의 학습내용으로 항목 종류를 짐작한다 */
  static String guessKind(String content) {
    String c = content.replace(" ", "");
    if (c.contains("단원테스트") || c.contains("단원평가")) {
      return "TEST";
    }
    if (c.contains("단원마무리")) {
      return "REVIEW";
    }
    if (c.contains("프린트")) {
      return "PRINT";
    }
    if (c.contains("익힘책") || c.contains("문제풀이") || c.contains("유형익히기") || c.contains("개념다지기")) {
      return "PRACTICE";
    }
    return "CONCEPT";
  }

  private static String key(String s) {
    return s == null ? "" : s.replaceAll("\\s+", "");
  }

  private void requireSubject(UUID subjectId) {
    boolean ok =
        jdbc.sql("select exists (select 1 from subject where id = ?)")
            .param(subjectId)
            .query(Boolean.class)
            .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과목을 찾을 수 없습니다.");
    }
  }

  private void requireUnit(UUID unitId) {
    boolean ok =
        jdbc.sql("select exists (select 1 from curriculum_unit where id = ?)")
            .param(unitId)
            .query(Boolean.class)
            .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "단원을 찾을 수 없습니다.");
    }
  }

  private void requireStudent(UUID studentId) {
    boolean ok =
        jdbc.sql("select exists (select 1 from student where id = ?)")
            .param(studentId)
            .query(Boolean.class)
            .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
  }

  private static void requireGrade(String grade) {
    if (!WorksheetStore.GRADES.contains(grade)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학년 값이 올바르지 않습니다: " + grade);
    }
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
