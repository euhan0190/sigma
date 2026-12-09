package com.sigma.billing;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 학생별 수강료 등록·변경 규칙 (FR-AC-060). 학생 등록(student 모듈)과 수강료 API가 함께 쓴다.
 *
 * <ul>
 *   <li>반 수강료는 금액을 비우면 반 기본 수강료로, 항목명을 비우면 "반 이름 + 수강료"로 채운다
 *   <li>개별 할인은 수강료를 넘을 수 없고 사유가 필요하다
 *   <li>같은 학생의 같은 반 수강료는 기간이 겹칠 수 없다 (DB 제약 ex_student_tuition_class_period와 같은 규칙)
 *   <li>청구서에 쓰인 항목은 지울 수 없고 청구 종료로 정리한다
 *   <li>모든 변경은 student_tuition_history에 남긴다
 * </ul>
 */
@Service
public class StudentTuitions {

  /** 학생 수강료 입력. amount가 null이면 반 기본 수강료를 쓴다(반 항목만). */
  public record TuitionInput(
      UUID classGroupId,
      String name,
      Long amount,
      long discount,
      String discountReason,
      YearMonth startMonth,
      YearMonth endMonth,
      String memo) {}

  private record ClassInfo(String name, long tuition) {}

  private final JdbcClient jdbc;

  StudentTuitions(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /** 학생 수강료를 만든다. enrollmentId는 반 배정과 함께 만들 때만 넘긴다. */
  @Transactional
  public UUID create(
      UUID tenantId, UUID studentId, UUID enrollmentId, TuitionInput input, UUID actor) {
    ClassInfo cg = input.classGroupId() == null ? null : classInfo(input.classGroupId());
    String name =
        blank(input.name()) ? (cg == null ? null : cg.name() + " 수강료") : input.name().strip();
    long amount = input.amount() != null ? input.amount() : cg == null ? -1 : cg.tuition();
    YearMonth start = input.startMonth() == null ? YearMonth.now(Months.KST) : input.startMonth();
    validate(name, amount, input.discount(), input.discountReason(), start, input.endMonth());
    if (cg != null) {
      requireNoOverlap(studentId, input.classGroupId(), start, input.endMonth(), null);
    }
    UUID id =
        jdbc.sql(
                """
                insert into student_tuition (tenant_id, student_id, class_group_id, enrollment_id, name, amount,
                                             discount_amount, discount_reason, start_month, end_month, memo,
                                             created_by, updated_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                studentId,
                input.classGroupId(),
                enrollmentId,
                name,
                amount,
                input.discount(),
                input.discount() > 0 ? input.discountReason().strip() : null,
                start.atDay(1),
                Months.toDate(input.endMonth()),
                blank(input.memo()) ? null : input.memo().strip(),
                actor,
                actor)
            .query(UUID.class)
            .single();
    history(id, "CREATE", actor);
    return id;
  }

  /** 금액·할인·기간·항목명·메모를 바꾼다. 연결된 반은 바꿀 수 없다(다른 반이면 새 항목으로 등록). */
  @Transactional
  public void update(UUID studentId, UUID id, TuitionInput input, UUID actor) {
    UUID classGroupId = classOf(studentId, id);
    if (blank(input.name())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "항목명을 입력하세요.");
    }
    if (input.amount() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "수강료를 입력하세요.");
    }
    if (input.startMonth() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "청구 시작 월을 입력하세요.");
    }
    validate(
        input.name(),
        input.amount(),
        input.discount(),
        input.discountReason(),
        input.startMonth(),
        input.endMonth());
    if (classGroupId != null) {
      requireNoOverlap(studentId, classGroupId, input.startMonth(), input.endMonth(), id);
    }
    jdbc.sql(
            """
            update student_tuition
               set name = ?, amount = ?, discount_amount = ?, discount_reason = ?, start_month = ?, end_month = ?,
                   memo = ?, updated_by = ?
             where id = ?
            """)
        .params(
            input.name().strip(),
            input.amount(),
            input.discount(),
            input.discount() > 0 ? input.discountReason().strip() : null,
            input.startMonth().atDay(1),
            Months.toDate(input.endMonth()),
            blank(input.memo()) ? null : input.memo().strip(),
            actor,
            id)
        .update();
    history(id, "UPDATE", actor);
  }

  /** 청구 종료: 지정한 월까지만 청구한다. 이미 발행된 청구서는 바뀌지 않는다. */
  @Transactional
  public void end(UUID studentId, UUID id, YearMonth endMonth, UUID actor) {
    classOf(studentId, id);
    LocalDate start =
        jdbc.sql("select start_month from student_tuition where id = ?")
            .param(id)
            .query(LocalDate.class)
            .single();
    if (endMonth.isBefore(YearMonth.from(start))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "종료 월이 시작 월보다 빠릅니다.");
    }
    jdbc.sql("update student_tuition set end_month = ?, updated_by = ? where id = ?")
        .params(endMonth.atDay(1), actor, id)
        .update();
    history(id, "END", actor);
  }

  /** 한 번도 청구되지 않은 항목만 지울 수 있다. */
  @Transactional
  public void delete(UUID studentId, UUID id, UUID actor) {
    classOf(studentId, id);
    boolean invoiced =
        jdbc.sql("select exists (select 1 from invoice_item where student_tuition_id = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (invoiced) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 청구된 수강료는 삭제할 수 없습니다. 청구 종료로 처리하세요.");
    }
    history(id, "DELETE", actor);
    jdbc.sql("delete from student_tuition where id = ?").param(id).update();
  }

  /** 휴원·퇴원 시: 그 달까지만 청구하도록 진행 중인 학생 수강료를 끝낸다. */
  @Transactional
  public int endAll(UUID studentId, LocalDate effectiveOn, UUID actor) {
    LocalDate month = effectiveOn.withDayOfMonth(1);
    List<UUID> ids =
        jdbc.sql(
                """
                update student_tuition set end_month = greatest(start_month, ?), updated_by = ?
                 where student_id = ? and (end_month is null or end_month > ?)
                returning id
                """)
            .params(month, actor, studentId, month)
            .query(UUID.class)
            .list();
    ids.forEach(id -> history(id, "END", actor));
    return ids.size();
  }

  /**
   * 반 배정에 맞는 수강료를 둔다. 이 반의 진행 중·예정 수강료가 이미 있으면 배정에 연결만 하고, 없으면 반 기본 수강료로 새로 만든다.
   *
   * @return 새로 만들었으면 true
   */
  @Transactional
  public boolean ensureForEnrollment(
      UUID tenantId, UUID studentId, UUID classGroupId, UUID enrollmentId, UUID actor) {
    LocalDate month = YearMonth.now(Months.KST).atDay(1);
    // 가장 늦게 시작하는 항목을 배정에 연결하고, 해제하며 끝내 둔 것이면 다시 계속 청구로 돌린다
    record Existing(UUID id, LocalDate end) {}
    Existing existing =
        jdbc.sql(
                """
                select id, end_month from student_tuition
                 where student_id = ? and class_group_id = ? and (end_month is null or end_month >= ?)
                 order by start_month desc limit 1
                """)
            .params(studentId, classGroupId, month)
            .query(
                (rs, i) ->
                    new Existing(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)))
            .optional()
            .orElse(null);
    if (existing != null) {
      jdbc.sql(
              "update student_tuition set enrollment_id = ?, end_month = null, updated_by = ? where id = ?")
          .params(enrollmentId, actor, existing.id())
          .update();
      if (existing.end() != null) {
        history(existing.id(), "UPDATE", actor);
      }
      return false;
    }
    create(
        tenantId,
        studentId,
        enrollmentId,
        new TuitionInput(classGroupId, null, null, 0, null, null, null, null),
        actor);
    return true;
  }

  /**
   * 학생의 이 반 월 수강료(최종 금액)를 정한다. amount가 null이면 반 기본 수강료로 되돌린다. 진행 중·예정 항목이 없으면 새로 만든다. 개별 할인은 새 금액을
   * 넘지 않게 줄인다.
   */
  @Transactional
  public void setClassAmount(
      UUID tenantId,
      UUID studentId,
      UUID classGroupId,
      UUID enrollmentId,
      Long amount,
      UUID actor) {
    long value = amount != null ? amount : classInfo(classGroupId).tuition();
    if (value < 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "수강료는 0원 이상입니다.");
    }
    LocalDate month = YearMonth.now(Months.KST).atDay(1);
    UUID id =
        jdbc.sql(
                """
                select id from student_tuition
                 where student_id = ? and class_group_id = ? and (end_month is null or end_month >= ?)
                 order by start_month desc limit 1
                """)
            .params(studentId, classGroupId, month)
            .query(UUID.class)
            .optional()
            .orElse(null);
    if (id == null) {
      create(
          tenantId,
          studentId,
          enrollmentId,
          new TuitionInput(classGroupId, null, value, 0, null, null, null, null),
          actor);
      return;
    }
    int n =
        jdbc.sql(
                """
                update student_tuition
                   set amount = ?, discount_amount = least(discount_amount, ?), updated_by = ?
                 where id = ? and amount <> ?
                """)
            .params(value, value, actor, id, value)
            .update();
    if (n > 0) {
      history(id, "UPDATE", actor);
    }
  }

  /** 반 없이 등록한 수강료 항목을 반 배정에 연결한다 (금액·할인은 그대로). */
  @Transactional
  public void linkToClass(
      UUID studentId, UUID id, UUID classGroupId, UUID enrollmentId, UUID actor) {
    if (classOf(studentId, id) != null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 반에 연결된 수강료 항목입니다.");
    }
    record Period(LocalDate start, LocalDate end) {}
    Period p =
        jdbc.sql("select start_month, end_month from student_tuition where id = ?")
            .param(id)
            .query(
                (rs, i) ->
                    new Period(rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class)))
            .single();
    requireNoOverlap(
        studentId,
        classGroupId,
        YearMonth.from(p.start()),
        p.end() == null ? null : YearMonth.from(p.end()),
        id);
    jdbc.sql(
            "update student_tuition set class_group_id = ?, enrollment_id = ?, updated_by = ? where id = ?")
        .params(classGroupId, enrollmentId, actor, id)
        .update();
    history(id, "UPDATE", actor);
  }

  /** 반 배정을 끝낼 때 그 반 수강료도 끝낸다: 이번 달까지 청구하고 다음 달부터 빠진다. */
  @Transactional
  public int endForClass(UUID studentId, UUID classGroupId, UUID actor) {
    LocalDate month = YearMonth.now(Months.KST).atDay(1);
    List<UUID> ids =
        jdbc.sql(
                """
                update student_tuition set end_month = greatest(start_month, ?), updated_by = ?
                 where student_id = ? and class_group_id = ? and (end_month is null or end_month > ?)
                returning id
                """)
            .params(month, actor, studentId, classGroupId, month)
            .query(UUID.class)
            .list();
    ids.forEach(id -> history(id, "END", actor));
    return ids.size();
  }

  private void validate(
      String name,
      long amount,
      long discount,
      String discountReason,
      YearMonth start,
      YearMonth end) {
    if (blank(name)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "항목명을 입력하세요.");
    }
    if (amount < 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "수강료를 입력하세요.");
    }
    if (discount < 0 || discount > amount) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "개별 할인은 수강료보다 클 수 없습니다.");
    }
    if (discount > 0 && blank(discountReason)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "개별 할인 사유를 입력하세요.");
    }
    if (end != null && end.isBefore(start)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "종료 월이 시작 월보다 빠릅니다.");
    }
  }

  private void requireNoOverlap(
      UUID studentId, UUID classGroupId, YearMonth start, YearMonth end, UUID selfId) {
    boolean overlap =
        jdbc.sql(
                """
                select exists (
                  select 1 from student_tuition
                   where student_id = ? and class_group_id = ? and id is distinct from ?
                     and daterange(start_month, end_month, '[]') && daterange(?, ?, '[]'))
                """)
            .params(studentId, classGroupId, selfId, start.atDay(1), Months.toDate(end))
            .query(Boolean.class)
            .single();
    if (overlap) {
      throw new BusinessException(ErrorCode.CONFLICT, "같은 반 수강료가 이미 같은 기간에 등록되어 있습니다.");
    }
  }

  private ClassInfo classInfo(UUID classGroupId) {
    return jdbc.sql("select name, tuition_amount from class_group where id = ?")
        .param(classGroupId)
        .query((rs, i) -> new ClassInfo(rs.getString(1), rs.getLong(2)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "반을 찾을 수 없습니다."));
  }

  /** 학생의 수강료 항목인지 확인하고 연결된 반을 돌려준다(없으면 null). */
  private UUID classOf(UUID studentId, UUID id) {
    return jdbc.sql("select class_group_id from student_tuition where id = ? and student_id = ?")
        .params(id, studentId)
        .query((rs, i) -> Optional.ofNullable(rs.getObject(1, UUID.class)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "수강료 항목을 찾을 수 없습니다."))
        .orElse(null);
  }

  /** 변경 후(삭제는 삭제 전) 상태를 이력으로 남긴다. */
  void history(UUID id, String action, UUID actor) {
    jdbc.sql(
            """
            insert into student_tuition_history (tenant_id, student_tuition_id, student_id, name, action, amount,
                                                 discount_amount, start_month, end_month, changed_by)
            select tenant_id, id, student_id, name, ?, amount, discount_amount, start_month, end_month, ?
              from student_tuition where id = ?
            """)
        .params(action, actor, id)
        .update();
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
