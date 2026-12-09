package com.sigma.student;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.LocalDate;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 반 배정(enrollment) 규칙. 학생 등록·학생 수정·반 화면의 수강생 추가가 함께 쓴다 (FR-AC-032). */
@Component
class Enrollments {

  private final JdbcClient jdbc;

  Enrollments(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /** 반 배정. 종료된 반·정원이 찬 반·이미 수강 중인 반은 거부한다 (반 행을 잠가 동시 등록에도 정원을 넘지 않게 함) */
  UUID enroll(UUID tenantId, UUID studentId, UUID classGroupId, LocalDate start) {
    record ClassRow(String name, Integer capacity, String status) {}
    ClassRow cg =
        jdbc.sql("select name, capacity, status from class_group where id = ? for update")
            .param(classGroupId)
            .query(
                (rs, i) ->
                    new ClassRow(rs.getString(1), rs.getObject(2, Integer.class), rs.getString(3)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "반을 찾을 수 없습니다."));
    if (!"ACTIVE".equals(cg.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, cg.name() + "은(는) 종료된 반입니다.");
    }
    if (isEnrolled(studentId, classGroupId)) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 " + cg.name() + "에 배정되어 있습니다.");
    }
    if (cg.capacity() != null) {
      long enrolled =
          jdbc.sql("select count(*) from enrollment where class_group_id = ? and end_date is null")
              .param(classGroupId)
              .query(Long.class)
              .single();
      if (enrolled >= cg.capacity()) {
        throw new BusinessException(
            ErrorCode.CONFLICT, cg.name() + " 정원(" + cg.capacity() + "명)이 찼습니다.");
      }
    }
    // 오늘 해제했다가 다시 배정하면 기간이 겹치므로, 오늘 끝난 배정은 다시 연다
    UUID reopened =
        jdbc.sql(
                """
                update enrollment set end_date = null, end_reason = null, updated_at = now()
                 where student_id = ? and class_group_id = ? and end_date >= ?
                returning id
                """)
            .params(studentId, classGroupId, start)
            .query(UUID.class)
            .optional()
            .orElse(null);
    if (reopened != null) {
      return reopened;
    }
    return jdbc.sql(
            "insert into enrollment (tenant_id, student_id, class_group_id, start_date) values (?, ?, ?, ?) returning id")
        .params(tenantId, studentId, classGroupId, start)
        .query(UUID.class)
        .single();
  }

  boolean isEnrolled(UUID studentId, UUID classGroupId) {
    return jdbc.sql(
            "select exists (select 1 from enrollment where student_id = ? and class_group_id = ? and end_date is null)")
        .params(studentId, classGroupId)
        .query(Boolean.class)
        .single();
  }
}
