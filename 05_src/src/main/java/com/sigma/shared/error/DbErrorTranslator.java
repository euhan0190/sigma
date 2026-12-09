package com.sigma.shared.error;

import java.util.Map;
import java.util.Optional;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/**
 * DB 제약 위반을 API 오류로 바꾼다. DB 오류 메시지(테이블·컬럼·값)는 응답에 노출하지 않는다.
 *
 * <p>제약 이름별 안내 문구를 먼저 찾고, 없으면 SQLSTATE로 분류한다.
 */
public final class DbErrorTranslator {

  /** 클라이언트에 보낼 오류. */
  public record Translation(ErrorCode code, String detail) {}

  private static final Map<String, Translation> BY_CONSTRAINT =
      Map.of(
          "ux_invoice_monthly_batch",
          new Translation(ErrorCode.CONFLICT, "해당 월에 이미 일괄 청구된 학생입니다"),
          "ex_enrollment_period",
          new Translation(ErrorCode.CONFLICT, "같은 기간에 이미 배정된 반입니다"),
          "ex_student_tuition_class_period",
          new Translation(ErrorCode.CONFLICT, "같은 반 수강료가 이미 같은 기간에 등록되어 있습니다"),
          "student_tenant_id_student_no_key",
          new Translation(ErrorCode.CONFLICT, "이미 사용 중인 학생 번호입니다"),
          "guardian_tenant_id_phone_hash_key",
          new Translation(ErrorCode.CONFLICT, "이미 등록된 보호자 연락처입니다"),
          "ex_student_schedule_period",
          new Translation(ErrorCode.CONFLICT, "같은 요일·시작 시각의 수업시간이 겹치는 기간에 이미 있습니다"));

  private static final Map<String, Translation> BY_SQL_STATE =
      Map.of(
          "23505", new Translation(ErrorCode.CONFLICT, ErrorCode.CONFLICT.title()),
          "23P01", new Translation(ErrorCode.CONFLICT, ErrorCode.CONFLICT.title()),
          "23503", new Translation(ErrorCode.VALIDATION_FAILED, "참조하는 데이터가 없습니다"),
          "23502", new Translation(ErrorCode.VALIDATION_FAILED, "필수 값이 없습니다"),
          "23514", new Translation(ErrorCode.VALIDATION_FAILED, "허용되지 않는 값입니다"),
          // RLS WITH CHECK 위반 등: 다른 학원 데이터에 쓰기를 시도한 경우
          "42501",
              new Translation(ErrorCode.PERMISSION_DENIED, ErrorCode.PERMISSION_DENIED.title()));

  private DbErrorTranslator() {}

  public static Optional<Translation> translate(Throwable exception) {
    PSQLException psql = findPsqlException(exception);
    if (psql == null) {
      return Optional.empty();
    }
    ServerErrorMessage server = psql.getServerErrorMessage();
    if (server != null && server.getConstraint() != null) {
      Translation byConstraint = BY_CONSTRAINT.get(server.getConstraint());
      if (byConstraint != null) {
        return Optional.of(byConstraint);
      }
    }
    return Optional.ofNullable(BY_SQL_STATE.get(psql.getSQLState()));
  }

  public static boolean isTenantBoundaryViolation(Translation translation) {
    return translation.code() == ErrorCode.PERMISSION_DENIED;
  }

  private static PSQLException findPsqlException(Throwable exception) {
    for (Throwable current = exception; current != null; current = current.getCause()) {
      if (current instanceof PSQLException psql) {
        return psql;
      }
      if (current.getCause() == current) {
        break;
      }
    }
    return null;
  }
}
