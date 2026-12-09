package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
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

/** 교과과정: 과목·학년(·학기)별 단원(대단원) 목록. AI 문제 생성에서 범위로 고르고, 진도표의 대단원이 된다. */
@RestController
@RequestMapping("/api/v1/academy/curriculum")
class CurriculumController {

  private static final String FEATURE = "LEARNING";

  record UnitRow(
      UUID id,
      UUID subjectId,
      String subjectName,
      String grade,
      Integer semester,
      String courseName,
      int sortOrder,
      String title,
      String description) {}

  record CreateUnit(
      @NotNull(message = "과목을 선택하세요") UUID subjectId,
      @NotBlank(message = "학년을 선택하세요") String grade,
      @Min(1) @Max(2) Integer semester,
      @Size(max = 50) String courseName,
      @NotBlank(message = "단원 이름을 입력하세요") @Size(max = 100) String title,
      @Size(max = 1000) String description) {}

  record UpdateUnit(
      @NotBlank(message = "학년을 선택하세요") String grade,
      @NotBlank(message = "단원 이름을 입력하세요") @Size(max = 100) String title,
      @Size(max = 1000) String description,
      @Min(0) Integer sortOrder,
      @Min(0) @Max(2) Integer semester,
      @Size(max = 50) String courseName) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  CurriculumController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  List<UnitRow> list(@RequestParam(required = false) UUID subjectId) {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select u.id, u.subject_id, s.name, u.grade, u.semester, u.course_name, u.sort_order, u.title, u.description
              from curriculum_unit u join subject s on s.id = u.subject_id
             where (?::uuid is null or u.subject_id = ?)
             order by s.sort_order, s.name, array_position(?::text[], u.grade) nulls last, u.semester nulls first,
                      u.sort_order, u.title
            """)
        .params(subjectId, subjectId, WorksheetStore.GRADES.toArray(String[]::new))
        .query(
            (rs, i) ->
                new UnitRow(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getObject(5, Integer.class),
                    rs.getString(6),
                    rs.getInt(7),
                    rs.getString(8),
                    rs.getString(9)))
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody CreateUnit r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireGrade(r.grade());
    boolean subject =
        jdbc.sql("select exists (select 1 from subject where id = ?)")
            .param(r.subjectId())
            .query(Boolean.class)
            .single();
    if (!subject) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "과목을 찾을 수 없습니다.");
    }
    return jdbc.sql(
            """
            insert into curriculum_unit (tenant_id, subject_id, grade, semester, course_name, sort_order, title, description)
            values (?, ?, ?, ?, ?,
                    (select coalesce(max(sort_order), 0) + 1 from curriculum_unit
                      where subject_id = ? and grade = ? and semester is not distinct from ?), ?, ?)
            returning id
            """)
        .params(
            user.tenantId(),
            r.subjectId(),
            r.grade(),
            r.semester(),
            blankToNull(r.courseName()),
            r.subjectId(),
            r.grade(),
            r.semester(),
            r.title().strip(),
            blankToNull(r.description()))
        .query(UUID.class)
        .single();
  }

  @PutMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody UpdateUnit r) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireGrade(r.grade());
    int n =
        jdbc.sql(
                """
                update curriculum_unit set grade = ?, title = ?, description = ?, sort_order = coalesce(?, sort_order),
                       semester = case when ?::int is null then semester when ? = 0 then null else ?::smallint end,
                       course_name = case when ?::text is null then course_name else nullif(?, '') end,
                       updated_at = now()
                 where id = ?
                """)
            .params(
                r.grade(),
                r.title().strip(),
                blankToNull(r.description()),
                r.sortOrder(),
                r.semester(),
                r.semester(),
                r.semester(),
                r.courseName(),
                r.courseName() == null ? null : r.courseName().strip(),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "단원을 찾을 수 없습니다.");
    }
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    if (jdbc.sql("delete from curriculum_unit where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "단원을 찾을 수 없습니다.");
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
