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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 과목·과정·강의실과 강사 목록 (FR-AC-030). 반 만들기·시간표의 선택지로도 쓴다. */
@RestController
@RequestMapping("/api/v1/academy")
class LessonSetupController {

  record SubjectRow(UUID id, String name, int classCount) {}

  record CourseRow(
      UUID id, UUID subjectId, String name, String textbook, String subject, int classCount) {}

  record ClassroomRow(UUID id, String name, int capacity, double weeklyHours) {}

  record TeacherRow(UUID id, String name, String subject, String roleCode) {}

  record Setup(
      List<SubjectRow> subjects,
      List<CourseRow> courses,
      List<ClassroomRow> classrooms,
      List<TeacherRow> teachers) {}

  record SaveSubject(@NotBlank(message = "과목 이름을 입력하세요") @Size(max = 30) String name) {}

  record SaveClassroom(
      @NotBlank(message = "강의실 이름을 입력하세요") @Size(max = 30) String name,
      @Min(value = 1, message = "정원은 1명 이상입니다") @Max(500) int capacity) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  LessonSetupController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping("/lesson-setup")
  @Transactional(readOnly = true)
  Setup setup() {
    guard.read(Permission.CLASS_READ);
    List<SubjectRow> subjects =
        jdbc.sql(
                """
                select s.id, s.name,
                       (select count(*) from class_group cg join course c on c.id = cg.course_id
                         where c.subject_id = s.id and cg.status = 'ACTIVE') as class_count
                  from subject s order by s.sort_order, s.name
                """)
            .query(
                (rs, i) ->
                    new SubjectRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getInt("class_count")))
            .list();
    List<CourseRow> courses =
        jdbc.sql(
                """
                select c.id, c.subject_id, c.name, c.textbook, s.name as subject,
                       (select count(*) from class_group cg where cg.course_id = c.id and cg.status = 'ACTIVE') as class_count
                  from course c join subject s on s.id = c.subject_id order by s.sort_order, s.name, c.name
                """)
            .query(
                (rs, i) ->
                    new CourseRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("subject_id", UUID.class),
                        rs.getString("name"),
                        rs.getString("textbook") == null ? "" : rs.getString("textbook"),
                        rs.getString("subject"),
                        rs.getInt("class_count")))
            .list();
    List<ClassroomRow> classrooms =
        jdbc.sql(
                """
                select r.id, r.name, coalesce(r.capacity, 0) as capacity,
                       coalesce((select sum(extract(epoch from (s.end_time - s.start_time)) / 3600)
                                   from class_schedule s join class_group cg on cg.id = s.class_group_id
                                  where s.classroom_id = r.id and cg.status = 'ACTIVE'
                                    and (s.valid_to is null or s.valid_to >= current_date)), 0) as weekly_hours
                  from classroom r order by r.name
                """)
            .query(
                (rs, i) ->
                    new ClassroomRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getInt("capacity"),
                        Math.round(rs.getDouble("weekly_hours") * 10) / 10.0))
            .list();
    List<TeacherRow> teachers =
        jdbc.sql(
                """
                select m.id, m.display_name, m.subject, r.code from tenant_member m join tenant_role r on r.id = m.role_id
                 where m.status = 'ACTIVE' and r.code in ('TEACHER', 'OWNER', 'MANAGER')
                 order by case r.code when 'TEACHER' then 0 else 1 end, m.display_name
                """)
            .query(
                (rs, i) ->
                    new TeacherRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("display_name"),
                        rs.getString("subject"),
                        rs.getString("code")))
            .list();
    return new Setup(subjects, courses, classrooms, teachers);
  }

  // ---------------------------------------------------------------------
  @PostMapping("/subjects")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  SubjectRow createSubject(@Valid @RequestBody SaveSubject r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    UUID id =
        jdbc.sql(
                "insert into subject (tenant_id, name, sort_order) values (?, ?, (select coalesce(max(sort_order), 0) + 1 from subject)) returning id")
            .params(user.tenantId(), r.name().strip())
            .query(UUID.class)
            .single();
    return new SubjectRow(id, r.name().strip(), 0);
  }

  @PutMapping("/subjects/{id}")
  @Transactional
  void renameSubject(@PathVariable UUID id, @Valid @RequestBody SaveSubject r) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql("update subject set name = ?, updated_at = now() where id = ?")
            .params(r.name().strip(), id)
            .update()
        == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  @DeleteMapping("/subjects/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteSubject(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql("select exists (select 1 from course where subject_id = ?)")
        .param(id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이 과목을 쓰는 반(과정)이 있어 삭제할 수 없습니다.");
    }
    jdbc.sql("delete from subject where id = ?").param(id).update();
  }

  @PostMapping("/classrooms")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  ClassroomRow createClassroom(@Valid @RequestBody SaveClassroom r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    UUID id =
        jdbc.sql(
                """
                insert into classroom (tenant_id, branch_id, name, capacity)
                values (?, (select id from branch where is_default), ?, ?) returning id
                """)
            .params(user.tenantId(), r.name().strip(), r.capacity())
            .query(UUID.class)
            .single();
    return new ClassroomRow(id, r.name().strip(), r.capacity(), 0);
  }

  @PutMapping("/classrooms/{id}")
  @Transactional
  void updateClassroom(@PathVariable UUID id, @Valid @RequestBody SaveClassroom r) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql("update classroom set name = ?, capacity = ?, updated_at = now() where id = ?")
            .params(r.name().strip(), r.capacity(), id)
            .update()
        == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  @DeleteMapping("/classrooms/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteClassroom(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql(
            "select exists (select 1 from class_schedule where classroom_id = ?) or exists (select 1 from lesson where classroom_id = ?)")
        .params(id, id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "시간표나 수업에서 쓰는 강의실이라 삭제할 수 없습니다.");
    }
    jdbc.sql("delete from classroom where id = ?").param(id).update();
  }
}
