package com.sigma.billing;

import com.sigma.billing.StudentTuitions.TuitionInput;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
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
 * 학생별 수강료 API (FR-AC-060). 월 일괄 청구는 이 수강료를 기준으로 금액을 계산한다.
 *
 * <p>반 수강료(class_group.tuition_amount)는 반 배정 시 채워 주는 기본값이며, 바꿔도 이미 등록된 학생 수강료는 그대로다 ({@code
 * applyToStudents}를 켜면 기본값을 그대로 쓰던 학생만 함께 바꾼다).
 */
@RestController
@RequestMapping("/api/v1/academy")
class StudentTuitionController {

  record TuitionRequest(
      UUID classGroupId,
      @Size(max = 100) String name,
      @PositiveOrZero(message = "수강료는 0원 이상입니다") Long amount,
      @PositiveOrZero(message = "할인은 0원 이상입니다") Long discount,
      @Size(max = 200) String discountReason,
      String startMonth,
      String endMonth,
      @Size(max = 500) String memo) {

    TuitionInput toInput() {
      return new TuitionInput(
          classGroupId,
          name,
          amount,
          discount == null ? 0 : discount,
          discountReason,
          Months.parse(startMonth, "청구 시작 월"),
          Months.parse(endMonth, "청구 종료 월"),
          memo);
    }
  }

  record EndRequest(@NotBlank(message = "종료 월을 입력하세요") String endMonth) {}

  record ClassTuitionRequest(
      @NotNull(message = "수강료를 입력하세요") @PositiveOrZero(message = "수강료는 0원 이상입니다") Long amount,
      boolean applyToStudents) {}

  record TuitionRow(
      UUID id,
      UUID studentId,
      UUID classGroupId,
      String className,
      Long defaultAmount,
      String name,
      long amount,
      long discount,
      String discountReason,
      String startMonth,
      String endMonth,
      String memo,
      String state) {}

  record ClassRef(UUID id, String name, long tuition) {}

  record TuitionList(List<TuitionRow> items, List<ClassRef> enrolledClasses) {}

  record Summary(
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String status,
      String classes,
      int itemCount,
      long amount,
      long discount,
      long net,
      boolean customized,
      List<String> missingClasses) {}

  record HistoryRow(
      UUID tuitionId,
      String name,
      String action,
      long amount,
      long discount,
      String startMonth,
      String endMonth,
      String changedBy,
      Instant changedAt) {}

  record ClassTuitionRow(
      UUID id,
      String name,
      String courseName,
      Integer capacity,
      int enrolled,
      long tuition,
      String billingType,
      int students,
      int differs) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final StudentTuitions tuitions;

  StudentTuitionController(DataSource dataSource, AccessGuard guard, StudentTuitions tuitions) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.tuitions = tuitions;
  }

  // ---------------------------------------------------------------------
  // 학생별 수강료 현황
  // ---------------------------------------------------------------------

  /** 학생별 수강료 현황. month(기본: 이번 달)에 유효한 항목 기준 */
  @GetMapping("/student-tuitions")
  @Transactional(readOnly = true)
  List<Summary> summaries(
      @RequestParam(required = false) String month,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String grade,
      @RequestParam(defaultValue = "false") boolean includeInactive) {
    guard.read(Permission.BILLING_READ);
    LocalDate m = monthOrNow(month).atDay(1);
    String keyword = q == null ? "" : q.strip();
    String g = grade == null ? "" : grade.strip();
    return jdbc.sql(
            """
            with active as (
              select t.student_id, count(*) as item_count, sum(t.amount) as amount, sum(t.discount_amount) as discount,
                     bool_or(t.discount_amount > 0 or t.class_group_id is null or t.amount <> cg.tuition_amount) as customized
                from student_tuition t left join class_group cg on cg.id = t.class_group_id
               where t.start_month <= ? and (t.end_month is null or t.end_month >= ?)
               group by t.student_id
            ), classes as (
              select e.student_id,
                     string_agg(cg.name, ', ' order by cg.name) as names,
                     coalesce(array_agg(cg.name order by cg.name) filter (where not exists (
                       select 1 from student_tuition t
                        where t.student_id = e.student_id and t.class_group_id = e.class_group_id
                          and t.start_month <= ? and (t.end_month is null or t.end_month >= ?))), '{}') as missing
                from enrollment e join class_group cg on cg.id = e.class_group_id
               where e.end_date is null
               group by e.student_id
            )
            select s.id, s.student_no, s.name, s.grade, s.status, c.names, c.missing,
                   coalesce(a.item_count, 0) as item_count, coalesce(a.amount, 0) as amount,
                   coalesce(a.discount, 0) as discount, coalesce(a.customized, false) as customized
              from student s
              left join active a on a.student_id = s.id
              left join classes c on c.student_id = s.id
             where (? or s.status = 'ENROLLED')
               and (? = '' or s.grade = ?)
               and (? = '' or s.name like '%' || ? || '%' or s.student_no = ?)
             order by s.student_no::bigint desc
            """)
        .params(m, m, m, m, includeInactive, g, g, keyword, keyword, keyword)
        .query(
            (rs, i) -> {
              long amount = rs.getLong("amount");
              long discount = rs.getLong("discount");
              return new Summary(
                  rs.getObject("id", UUID.class),
                  rs.getString("student_no"),
                  rs.getString("name"),
                  rs.getString("grade"),
                  rs.getString("status"),
                  rs.getString("names") == null ? "" : rs.getString("names"),
                  rs.getInt("item_count"),
                  amount,
                  discount,
                  amount - discount,
                  rs.getBoolean("customized"),
                  strings(rs.getArray("missing")));
            })
        .list();
  }

  // ---------------------------------------------------------------------
  // 한 학생의 수강료
  // ---------------------------------------------------------------------

  @GetMapping("/students/{studentId}/tuitions")
  @Transactional(readOnly = true)
  TuitionList list(@PathVariable UUID studentId) {
    guard.read(Permission.BILLING_READ);
    requireStudent(studentId);
    LocalDate now = YearMonth.now(Months.KST).atDay(1);
    List<TuitionRow> items =
        jdbc.sql(
                """
                select t.*, cg.name as class_name, cg.tuition_amount as default_amount,
                       case when t.end_month < ? then 'ENDED' when t.start_month > ? then 'SCHEDULED' else 'ACTIVE' end as state
                  from student_tuition t left join class_group cg on cg.id = t.class_group_id
                 where t.student_id = ?
                 order by case when t.end_month < ? then 2 when t.start_month > ? then 1 else 0 end, t.start_month, t.created_at
                """)
            .params(now, now, studentId, now, now)
            .query(
                (rs, i) ->
                    new TuitionRow(
                        rs.getObject("id", UUID.class),
                        studentId,
                        rs.getObject("class_group_id", UUID.class),
                        rs.getString("class_name"),
                        rs.getObject("default_amount", Long.class),
                        rs.getString("name"),
                        rs.getLong("amount"),
                        rs.getLong("discount_amount"),
                        rs.getString("discount_reason"),
                        Months.format(rs.getObject("start_month", LocalDate.class)),
                        Months.format(rs.getObject("end_month", LocalDate.class)),
                        rs.getString("memo"),
                        rs.getString("state")))
            .list();
    List<ClassRef> classes =
        jdbc.sql(
                """
                select cg.id, cg.name, cg.tuition_amount from enrollment e join class_group cg on cg.id = e.class_group_id
                 where e.student_id = ? and e.end_date is null order by cg.name
                """)
            .param(studentId)
            .query(
                (rs, i) ->
                    new ClassRef(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)))
            .list();
    return new TuitionList(items, classes);
  }

  @PostMapping("/students/{studentId}/tuitions")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Map<String, UUID> create(@PathVariable UUID studentId, @Valid @RequestBody TuitionRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    requireStudent(studentId);
    UUID id = tuitions.create(user.tenantId(), studentId, null, r.toInput(), user.memberId());
    return Map.of("id", id);
  }

  @PutMapping("/students/{studentId}/tuitions/{id}")
  @Transactional
  void update(
      @PathVariable UUID studentId, @PathVariable UUID id, @Valid @RequestBody TuitionRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    tuitions.update(studentId, id, r.toInput(), user.memberId());
  }

  @PostMapping("/students/{studentId}/tuitions/{id}/end")
  @Transactional
  void end(@PathVariable UUID studentId, @PathVariable UUID id, @Valid @RequestBody EndRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    tuitions.end(studentId, id, Months.parse(r.endMonth(), "종료 월"), user.memberId());
  }

  @DeleteMapping("/students/{studentId}/tuitions/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID studentId, @PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    tuitions.delete(studentId, id, user.memberId());
  }

  /** 학생 수강료 변경 이력 (최근 순) */
  @GetMapping("/students/{studentId}/tuitions/history")
  @Transactional(readOnly = true)
  List<HistoryRow> history(@PathVariable UUID studentId) {
    guard.read(Permission.BILLING_READ);
    requireStudent(studentId);
    return jdbc.sql(
            """
            select h.student_tuition_id, h.name, h.action, h.amount, h.discount_amount, h.start_month, h.end_month,
                   m.display_name, h.changed_at
              from student_tuition_history h
              left join tenant_member m on m.id = h.changed_by
             where h.student_id = ?
             order by h.changed_at desc, h.id desc
             limit 200
            """)
        .param(studentId)
        .query(
            (rs, i) ->
                new HistoryRow(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getLong(4),
                    rs.getLong(5),
                    Months.format(rs.getObject(6, LocalDate.class)),
                    Months.format(rs.getObject(7, LocalDate.class)),
                    rs.getString(8),
                    rs.getTimestamp(9).toInstant()))
        .list();
  }

  // ---------------------------------------------------------------------
  // 반 기본 수강료
  // ---------------------------------------------------------------------

  @GetMapping("/tuition/class-groups")
  @Transactional(readOnly = true)
  List<ClassTuitionRow> classGroups() {
    guard.read(Permission.BILLING_READ);
    LocalDate now = YearMonth.now(Months.KST).atDay(1);
    return jdbc.sql(
            """
            select cg.id, cg.name, c.name as course_name, cg.capacity, cg.tuition_amount, cg.billing_type,
                   (select count(*) from enrollment e where e.class_group_id = cg.id and e.end_date is null) as enrolled,
                   count(t.id) as students,
                   count(t.id) filter (where t.amount <> cg.tuition_amount) as differs
              from class_group cg
              join course c on c.id = cg.course_id
              left join student_tuition t on t.class_group_id = cg.id
                    and t.start_month <= ? and (t.end_month is null or t.end_month >= ?)
             where cg.status = 'ACTIVE'
             group by cg.id, c.name
             order by cg.name
            """)
        .params(now, now)
        .query(
            (rs, i) ->
                new ClassTuitionRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("course_name"),
                    rs.getObject("capacity", Integer.class),
                    rs.getInt("enrolled"),
                    rs.getLong("tuition_amount"),
                    rs.getString("billing_type"),
                    rs.getInt("students"),
                    rs.getInt("differs")))
        .list();
  }

  /** 반 기본 수강료 변경. applyToStudents면 기본값을 그대로 쓰던 진행 중인 학생 수강료도 함께 바꾼다. */
  @PutMapping("/class-groups/{classGroupId}/tuition")
  @Transactional
  Map<String, Integer> updateClassTuition(
      @PathVariable UUID classGroupId, @Valid @RequestBody ClassTuitionRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    Long before =
        jdbc.sql("select tuition_amount from class_group where id = ? for update")
            .param(classGroupId)
            .query(Long.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "반을 찾을 수 없습니다."));
    int changed = 0;
    if (r.applyToStudents() && before.longValue() != r.amount()) {
      LocalDate now = YearMonth.now(Months.KST).atDay(1);
      List<UUID> ids =
          jdbc.sql(
                  """
                  update student_tuition
                     set amount = ?, discount_amount = least(discount_amount, ?), updated_by = ?
                   where class_group_id = ? and amount = ? and (end_month is null or end_month >= ?)
                  returning id
                  """)
              .params(r.amount(), r.amount(), user.memberId(), classGroupId, before, now)
              .query(UUID.class)
              .list();
      ids.forEach(id -> tuitions.history(id, "UPDATE", user.memberId()));
      changed = ids.size();
    }
    jdbc.sql("update class_group set tuition_amount = ? where id = ?")
        .params(r.amount(), classGroupId)
        .update();
    return Map.of("changed", changed);
  }

  private void requireStudent(UUID studentId) {
    boolean exists =
        jdbc.sql("select exists (select 1 from student where id = ?)")
            .param(studentId)
            .query(Boolean.class)
            .single();
    if (!exists) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
  }

  private static YearMonth monthOrNow(String month) {
    YearMonth m = Months.parse(month, "월");
    return m == null ? YearMonth.now(Months.KST) : m;
  }

  private static List<String> strings(Array array) throws SQLException {
    return array == null ? List.of() : List.of((String[]) array.getArray());
  }
}
