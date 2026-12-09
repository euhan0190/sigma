package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 과제·시험 (FR-AC-050~051). 요금제 기능 LEARNING이 있어야 한다.
 *
 * <ul>
 *   <li>과제는 반 전체(그 반의 현재 수강생 모두) 또는 고른 학생에게 낸다. 받은 학생마다 '미제출' 행을 만들고, 등록한 뒤에도 학생을 더하거나 뺄 수 있다
 *   <li>시험을 등록하면 수강생마다 빈 점수 행을 만든다. 평균·최고·최저·석차는 응시한 점수로 계산한다(동점은 같은 석차)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class LearningController {

  private static final String FEATURE = "LEARNING";

  /**
   * @param target CLASS(반 전체) / STUDENTS(학생 선택)
   * @param students 학생 선택 과제의 대상 학생 이름 (반 전체면 비움)
   * @param unitId 연결한 진도표 대단원 (없으면 null)
   */
  record AssignmentRow(
      UUID id,
      UUID classGroupId,
      String title,
      Instant dueAt,
      int submitted,
      int total,
      String className,
      String teacher,
      String target,
      List<String> students,
      UUID unitId,
      String unitTitle) {}

  /** 반 전체: classGroupId만. 학생 선택: studentIds (classGroupId가 있으면 그 반 과제로 표시) */
  record CreateAssignment(
      UUID classGroupId,
      @Size(max = 300) List<@NotNull UUID> studentIds,
      @NotBlank(message = "과제 제목을 입력하세요") @Size(max = 100) String title,
      @Size(max = 2000) String description,
      @NotNull(message = "마감 일시를 정하세요") Instant dueAt,
      UUID unitId) {}

  record AddStudents(@NotNull @Size(min = 1, max = 300) List<@NotNull UUID> studentIds) {}

  record SubmissionRow(
      UUID studentId, String name, String status, Instant submittedAt, String feedback) {}

  record SubmissionChange(
      @NotNull UUID studentId,
      @NotNull @Pattern(regexp = "NOT_SUBMITTED|SUBMITTED|COMPLETED|INCOMPLETE") String status,
      @Size(max = 500) String feedback) {}

  record ScoreRow(UUID studentId, String name, Double score, Integer rank) {}

  record ExamRow(
      UUID id,
      UUID classGroupId,
      String name,
      LocalDate date,
      double maxScore,
      String className,
      double average,
      double max,
      double min,
      int taken,
      List<ScoreRow> rows,
      UUID unitId,
      String unitTitle) {}

  record CreateExam(
      @NotNull(message = "반을 선택하세요") UUID classGroupId,
      @NotBlank(message = "시험 이름을 입력하세요") @Size(max = 60) String name,
      @NotNull(message = "시험일을 정하세요") LocalDate date,
      @DecimalMin("1") @DecimalMax("1000") BigDecimal maxScore,
      UUID unitId) {}

  record ScoreChange(
      @NotNull UUID studentId, @DecimalMin("0") @DecimalMax("1000") BigDecimal score) {}

  /**
   * 제출·채점 통합 목록 한 줄: 일반 과제(HOMEWORK)와 AI 학습지(WORKSHEET)를 같은 모양으로 보여 준다.
   *
   * @param id HOMEWORK는 과제 id, WORKSHEET는 학습지 배정 id
   * @param status SENT(미제출) / SUBMITTED(확인·채점 대기) / GRADED(확인·채점 끝)
   * @param rawStatus 원래 상태 (과제: NOT_SUBMITTED·SUBMITTED·COMPLETED·INCOMPLETE)
   */
  record LearningSubmission(
      String kind,
      UUID id,
      UUID studentId,
      String studentName,
      String grade,
      String title,
      String className,
      String status,
      String rawStatus,
      LocalDate dueOn,
      Instant submittedAt,
      Double score,
      Double maxScore,
      String feedback) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  LearningController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  // =====================================================================
  // 과제
  // =====================================================================
  @GetMapping("/assignments")
  @Transactional(readOnly = true)
  List<AssignmentRow> assignments() {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select a.id, a.class_group_id, a.title, a.due_at, a.target, cg.name as class_name,
                   a.unit_id, u.title as unit_title,
                   coalesce(m.display_name, cm.display_name) as teacher,
                   count(s.id) filter (where s.status in ('SUBMITTED', 'COMPLETED')) as submitted, count(s.id) as total,
                   array_remove(array_agg(st.name order by st.name), null) as students
              from assignment a left join class_group cg on cg.id = a.class_group_id
              left join tenant_member m on m.id = cg.teacher_member_id
              left join tenant_member cm on cm.id = a.created_by
              left join curriculum_unit u on u.id = a.unit_id
              left join assignment_submission s on s.assignment_id = a.id
              left join student st on st.id = s.student_id
             group by a.id, cg.name, u.title, m.display_name, cm.display_name
             order by a.due_at desc nulls last
            """)
        .query(
            (rs, i) ->
                new AssignmentRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("class_group_id", UUID.class),
                    rs.getString("title"),
                    instant(rs.getTimestamp("due_at")),
                    rs.getInt("submitted"),
                    rs.getInt("total"),
                    rs.getString("class_name") == null ? "개별 과제" : rs.getString("class_name"),
                    rs.getString("teacher") == null ? "-" : rs.getString("teacher"),
                    rs.getString("target"),
                    "STUDENTS".equals(rs.getString("target"))
                        ? List.of((String[]) rs.getArray("students").getArray())
                        : List.of(),
                    rs.getObject("unit_id", UUID.class),
                    rs.getString("unit_title")))
        .list();
  }

  @PostMapping("/assignments")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID createAssignment(@Valid @RequestBody CreateAssignment r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    boolean perStudent = r.studentIds() != null && !r.studentIds().isEmpty();
    if (!perStudent && r.classGroupId() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "반을 선택하거나 과제를 낼 학생을 고르세요.");
    }
    if (r.classGroupId() != null) {
      requireClass(r.classGroupId());
    }
    requireUnit(r.unitId());
    UUID id =
        jdbc.sql(
                """
                insert into assignment (tenant_id, class_group_id, target, title, description, due_at, created_by, unit_id)
                values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                r.classGroupId(),
                perStudent ? "STUDENTS" : "CLASS",
                r.title().strip(),
                r.description() == null || r.description().isBlank()
                    ? null
                    : r.description().strip(),
                OffsetDateTime.ofInstant(r.dueAt(), ZoneOffset.UTC),
                user.memberId(),
                r.unitId())
            .query(UUID.class)
            .single();
    if (perStudent) {
      addStudents(user, id, r.studentIds());
    } else {
      jdbc.sql(
              """
              insert into assignment_submission (tenant_id, assignment_id, student_id)
              select e.tenant_id, ?, e.student_id from enrollment e join student st on st.id = e.student_id
               where e.class_group_id = ? and e.end_date is null and st.status = 'ENROLLED'
              """)
          .params(id, r.classGroupId())
          .update();
    }
    return id;
  }

  /** 등록한 과제에 학생을 더한다 (이미 받은 학생은 그대로) */
  @PostMapping("/assignments/{id}/students")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void addAssignmentStudents(@PathVariable UUID id, @Valid @RequestBody AddStudents r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireAssignment(id);
    addStudents(user, id, r.studentIds());
  }

  /** 과제를 받은 학생에서 뺀다 (제출 기록도 지운다) */
  @DeleteMapping("/assignments/{id}/students/{studentId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void removeAssignmentStudent(@PathVariable UUID id, @PathVariable UUID studentId) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireAssignment(id);
    if (jdbc.sql("delete from assignment_submission where assignment_id = ? and student_id = ?")
            .params(id, studentId)
            .update()
        == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과제를 받은 학생이 아닙니다.");
    }
  }

  private void addStudents(CurrentUser user, UUID assignmentId, List<UUID> studentIds) {
    List<UUID> ids = studentIds.stream().distinct().toList();
    long found =
        jdbc.sql("select count(*) from student where id = any(?) and status <> 'WITHDRAWN'")
            .param(ids.toArray(UUID[]::new))
            .query(Long.class)
            .single();
    if (found != ids.size()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없거나 퇴원한 학생이 있습니다.");
    }
    for (UUID studentId : ids) {
      jdbc.sql(
              """
              insert into assignment_submission (tenant_id, assignment_id, student_id) values (?, ?, ?)
              on conflict (assignment_id, student_id) do nothing
              """)
          .params(user.tenantId(), assignmentId, studentId)
          .update();
    }
  }

  private void requireAssignment(UUID id) {
    if (!jdbc.sql("select exists (select 1 from assignment where id = ?)")
        .param(id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과제를 찾을 수 없습니다.");
    }
  }

  @GetMapping("/assignments/{id}/submissions")
  @Transactional(readOnly = true)
  List<SubmissionRow> submissions(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select s.student_id, st.name, s.status, s.submitted_at, s.feedback
              from assignment_submission s join student st on st.id = s.student_id
             where s.assignment_id = ? order by st.name
            """)
        .param(id)
        .query(
            (rs, i) ->
                new SubmissionRow(
                    rs.getObject("student_id", UUID.class),
                    rs.getString("name"),
                    rs.getString("status"),
                    instant(rs.getTimestamp("submitted_at")),
                    rs.getString("feedback")))
        .list();
  }

  @PutMapping("/assignments/{id}/submissions")
  @Transactional
  void saveSubmissions(@PathVariable UUID id, @Valid @RequestBody List<SubmissionChange> changes) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    for (SubmissionChange c : changes) {
      jdbc.sql(
              """
              update assignment_submission
                 set status = ?, feedback = ?, updated_at = now(),
                     submitted_at = case when ? in ('SUBMITTED', 'COMPLETED') then coalesce(submitted_at, now()) else null end
               where assignment_id = ? and student_id = ?
              """)
          .params(c.status(), c.feedback(), c.status(), id, c.studentId())
          .update();
    }
  }

  // =====================================================================
  // 제출·채점 통합 목록 (과제 + AI 학습지)
  // =====================================================================
  @GetMapping("/learning-submissions")
  @Transactional(readOnly = true)
  List<LearningSubmission> learningSubmissions(@RequestParam(required = false) String status) {
    guard.read(Permission.LEARNING_READ);
    if (status != null && !List.of("SENT", "SUBMITTED", "GRADED").contains(status)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "상태 값이 올바르지 않습니다.");
    }
    return jdbc.sql(
            """
            select * from (
              select 'HOMEWORK' as kind, a.id, s.student_id, st.name as student_name, st.grade, a.title,
                     coalesce(cg.name, '개별 과제') as class_name,
                     case s.status when 'NOT_SUBMITTED' then 'SENT' when 'SUBMITTED' then 'SUBMITTED' else 'GRADED' end as status,
                     s.status as raw_status, (a.due_at at time zone 'Asia/Seoul')::date as due_on, s.submitted_at,
                     null::numeric as score, null::numeric as max_score, s.feedback
                from assignment_submission s join assignment a on a.id = s.assignment_id
                join student st on st.id = s.student_id
                left join class_group cg on cg.id = a.class_group_id
              union all
              select 'WORKSHEET', wa.id, wa.student_id, st.name, st.grade, w.title, null, wa.status, wa.status,
                     wa.due_on, wa.submitted_at, wa.score, wa.max_score, wa.feedback
                from worksheet_assignment wa join worksheet w on w.id = wa.worksheet_id
                join student st on st.id = wa.student_id
            ) x
             where (?::text is null or x.status = ?)
             order by x.submitted_at desc nulls last, x.due_on desc nulls last, x.student_name
             limit 2000
            """)
        .params(status, status)
        .query(
            (rs, i) ->
                new LearningSubmission(
                    rs.getString("kind"),
                    rs.getObject("id", UUID.class),
                    rs.getObject("student_id", UUID.class),
                    rs.getString("student_name"),
                    rs.getString("grade"),
                    rs.getString("title"),
                    rs.getString("class_name"),
                    rs.getString("status"),
                    rs.getString("raw_status"),
                    rs.getObject("due_on", LocalDate.class),
                    instant(rs.getTimestamp("submitted_at")),
                    number(rs.getBigDecimal("score")),
                    number(rs.getBigDecimal("max_score")),
                    rs.getString("feedback")))
        .list();
  }

  // =====================================================================
  // 시험·성적
  // =====================================================================
  @GetMapping("/exams")
  @Transactional(readOnly = true)
  List<ExamRow> exams() {
    guard.read(Permission.LEARNING_READ);
    Map<UUID, List<ScoreRow>> scores = new LinkedHashMap<>();
    jdbc.sql(
            """
            select es.exam_id, es.student_id, st.name, es.score from exam_score es join student st on st.id = es.student_id
             order by es.exam_id, es.score desc nulls last, st.name
            """)
        .query()
        .listOfRows()
        .forEach(
            row ->
                scores
                    .computeIfAbsent((UUID) row.get("exam_id"), k -> new ArrayList<>())
                    .add(
                        new ScoreRow(
                            (UUID) row.get("student_id"),
                            (String) row.get("name"),
                            row.get("score") == null
                                ? null
                                : ((BigDecimal) row.get("score")).doubleValue(),
                            null)));
    return jdbc.sql(
            """
            select e.id, e.class_group_id, e.name, e.exam_date, e.max_score, cg.name as class_name,
                   e.unit_id, u.title as unit_title
              from exam e join class_group cg on cg.id = e.class_group_id
              left join curriculum_unit u on u.id = e.unit_id
             order by e.exam_date desc, cg.name
            """)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              List<ScoreRow> ranked = rank(scores.getOrDefault(id, List.of()));
              List<Double> valid =
                  ranked.stream().map(ScoreRow::score).filter(s -> s != null).toList();
              return new ExamRow(
                  id,
                  rs.getObject("class_group_id", UUID.class),
                  rs.getString("name"),
                  rs.getObject("exam_date", LocalDate.class),
                  rs.getBigDecimal("max_score").doubleValue(),
                  rs.getString("class_name"),
                  valid.isEmpty()
                      ? 0
                      : Math.round(
                              valid.stream().mapToDouble(Double::doubleValue).average().orElse(0)
                                  * 10)
                          / 10.0,
                  valid.stream().mapToDouble(Double::doubleValue).max().orElse(0),
                  valid.stream().mapToDouble(Double::doubleValue).min().orElse(0),
                  valid.size(),
                  ranked,
                  rs.getObject("unit_id", UUID.class),
                  rs.getString("unit_title"));
            })
        .list();
  }

  @PostMapping("/exams")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID createExam(@Valid @RequestBody CreateExam r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireClass(r.classGroupId());
    requireUnit(r.unitId());
    UUID id =
        jdbc.sql(
                "insert into exam (tenant_id, class_group_id, name, exam_date, max_score, unit_id) values (?, ?, ?, ?, ?, ?) returning id")
            .params(
                user.tenantId(),
                r.classGroupId(),
                r.name().strip(),
                r.date(),
                r.maxScore() == null ? BigDecimal.valueOf(100) : r.maxScore(),
                r.unitId())
            .query(UUID.class)
            .single();
    jdbc.sql(
            """
            insert into exam_score (tenant_id, exam_id, student_id)
            select e.tenant_id, ?, e.student_id from enrollment e join student st on st.id = e.student_id
             where e.class_group_id = ? and e.end_date is null and st.status = 'ENROLLED'
            """)
        .params(id, r.classGroupId())
        .update();
    return id;
  }

  /** 점수 입력(빈 값 = 미응시). 만점보다 큰 점수는 받지 않는다 */
  @PutMapping("/exams/{id}/scores")
  @Transactional
  void saveScores(@PathVariable UUID id, @Valid @RequestBody List<ScoreChange> changes) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    BigDecimal max =
        jdbc.sql("select max_score from exam where id = ?")
            .param(id)
            .query(BigDecimal.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "시험을 찾을 수 없습니다."));
    for (ScoreChange c : changes) {
      if (c.score() != null && c.score().compareTo(max) > 0) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED,
            "점수는 만점(" + max.stripTrailingZeros().toPlainString() + "점)을 넘을 수 없습니다.");
      }
      int n =
          jdbc.sql(
                  "update exam_score set score = ?, updated_at = now() where exam_id = ? and student_id = ?")
              .params(c.score(), id, c.studentId())
              .update();
      if (n == 0) {
        jdbc.sql(
                "insert into exam_score (tenant_id, exam_id, student_id, score) select tenant_id, id, ?, ? from exam where id = ?")
            .params(c.studentId(), c.score(), id)
            .update();
      }
    }
  }

  /** 점수 높은 순 석차 (동점 같은 석차, 미응시는 석차 없음) */
  private static List<ScoreRow> rank(List<ScoreRow> rows) {
    List<ScoreRow> sorted = new ArrayList<>(rows);
    sorted.sort(
        Comparator.comparing(
            (ScoreRow r) -> r.score() == null ? Double.NEGATIVE_INFINITY : r.score(),
            Comparator.reverseOrder()));
    List<ScoreRow> out = new ArrayList<>();
    for (int i = 0; i < sorted.size(); i++) {
      ScoreRow r = sorted.get(i);
      Integer rank = null;
      if (r.score() != null) {
        int higher = 0;
        for (ScoreRow o : sorted) {
          if (o.score() != null && o.score() > r.score()) {
            higher++;
          }
        }
        rank = higher + 1;
      }
      out.add(new ScoreRow(r.studentId(), r.name(), r.score(), rank));
    }
    return out;
  }

  private void requireClass(UUID classGroupId) {
    if (!jdbc.sql("select exists (select 1 from class_group where id = ? and status = 'ACTIVE')")
        .param(classGroupId)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "운영 중인 반을 찾을 수 없습니다.");
    }
  }

  /** 연결할 진도표 대단원 (없으면 검사하지 않음) */
  private void requireUnit(UUID unitId) {
    if (unitId != null
        && !jdbc.sql("select exists (select 1 from curriculum_unit where id = ?)")
            .param(unitId)
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "진도표 단원을 찾을 수 없습니다.");
    }
  }

  private static Double number(BigDecimal value) {
    return value == null ? null : value.doubleValue();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
