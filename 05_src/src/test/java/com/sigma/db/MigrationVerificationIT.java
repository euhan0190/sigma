package com.sigma.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/**
 * V1 마이그레이션의 핵심 제약과 RLS를 실제 PostgreSQL에서 검증한다.
 *
 * <p>06_tests/02_integration/01_ddl-verify.sql 시나리오(T1~T12)를 JUnit으로 옮긴 것이다(T-003).
 */
class MigrationVerificationIT extends IntegrationTestSupport {

  private Academy academyA;
  private Academy academyB;
  private UUID studentA1;
  private UUID studentB1;

  @BeforeEach
  void seed() {
    academyA = testData().academy("A학원");
    academyB = testData().academy("B학원");
    studentA1 = testData().student(academyA, "1", "김A");
    testData().student(academyA, "2", "이A");
    studentB1 = testData().student(academyB, "1", "박B");
  }

  @Test
  @DisplayName("T1 다른 학원 지점에 학생을 넣으면 복합 FK가 막는다")
  void compositeForeignKeyBlocksCrossTenantReference() {
    assertThatThrownBy(
            () ->
                platformDb
                    .jdbc()
                    .sql(
                        "insert into student (tenant_id, branch_id, student_no, name) values (?, ?, '99', '침입')")
                    .params(academyB.tenantId(), academyA.branchId())
                    .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  @DisplayName("T2 테넌트 컨텍스트가 없으면 아무 행도 보이지 않는다")
  void noTenantContextSeesNothing() {
    long visible = inTransaction(() -> countStudents());
    assertThat(visible).isZero();
  }

  @Test
  @DisplayName("T3 A학원 컨텍스트에서는 A학원 행만 보인다")
  void tenantSeesOnlyOwnRows() {
    long visible = inTenant(academyA.tenantId(), this::countStudents);
    long others =
        inTenant(
            academyA.tenantId(),
            () ->
                appJdbc()
                    .sql("select count(*) from student where tenant_id <> ?")
                    .param(academyA.tenantId())
                    .query(Long.class)
                    .single());
    assertThat(visible).isEqualTo(2);
    assertThat(others).isZero();
  }

  @Test
  @DisplayName("T4 A학원 컨텍스트에서 B학원 행을 넣으면 RLS가 막는다")
  void rlsBlocksInsertIntoOtherTenant() {
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () ->
                        appJdbc()
                            .sql(
                                "insert into student (tenant_id, branch_id, student_no, name) values (?, ?, '98', '침입')")
                            .params(academyB.tenantId(), academyB.branchId())
                            .update()))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("row-level security");
  }

  @Test
  @DisplayName("T5 A학원 컨텍스트에서 B학원 행을 수정하면 0건이다")
  void rlsHidesOtherTenantRowsFromUpdate() {
    int updated =
        inTenant(
            academyA.tenantId(),
            () ->
                appJdbc()
                    .sql("update student set name = '변조' where id = ?")
                    .param(studentB1)
                    .update());
    String name =
        platformDb
            .jdbc()
            .sql("select name from student where id = ?")
            .param(studentB1)
            .query(String.class)
            .single();
    assertThat(updated).isZero();
    assertThat(name).isEqualTo("박B");
  }

  @Test
  @DisplayName("T6 트랜잭션이 끝나면 테넌트 설정이 커넥션에 남지 않는다")
  void tenantSettingDoesNotLeakAcrossTransactions() {
    inTenant(academyA.tenantId(), this::countStudents);
    for (int i = 0; i < 10; i++) {
      String setting =
          inTransaction(
              () ->
                  appJdbc()
                      .sql("select nullif(current_setting('app.tenant_id', true), '')")
                      .query(String.class)
                      .optional()
                      .orElse(null));
      assertThat(setting).isNull();
    }
  }

  @Test
  @DisplayName("T7 같은 반에 기간이 겹치게 배정할 수 없다")
  void overlappingEnrollmentIsRejected() {
    UUID classGroupId = testData().classGroup(academyA, "중2A반", 300_000);
    inTenant(academyA.tenantId(), () -> enroll(classGroupId, LocalDate.of(2026, 3, 1), null));
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () ->
                        enroll(classGroupId, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 6, 30))))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ex_enrollment_period");
  }

  @Test
  @DisplayName("T8 같은 학생·같은 월의 일괄 청구는 한 번만 만들어진다")
  void duplicateMonthlyInvoiceIsRejected() {
    inTenant(academyA.tenantId(), () -> monthlyInvoice("2026-03-0001"));
    assertThatThrownBy(() -> inTenant(academyA.tenantId(), () -> monthlyInvoice("2026-03-0002")))
        .isInstanceOf(DuplicateKeyException.class)
        .hasMessageContaining("ux_invoice_monthly_batch");
  }

  @Test
  @DisplayName("T9 청구 금액 합계가 맞지 않으면 저장되지 않는다")
  void invoiceTotalMustMatch() {
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () ->
                        appJdbc()
                            .sql(
                                """
                                insert into invoice (tenant_id, branch_id, student_id, invoice_no, source, title,
                                                     gross_amount, discount_amount, total_amount, due_date)
                                values (?, ?, ?, 'M-1', 'MANUAL', '교재비', 30000, 0, 99999, ?)
                                """)
                            .params(
                                academyA.tenantId(),
                                academyA.branchId(),
                                studentA1,
                                LocalDate.of(2026, 3, 10))
                            .update()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("invoice_check");
  }

  @Test
  @DisplayName("T10 수정하면 updated_at이 갱신된다")
  void updatedAtTriggerRuns() {
    boolean updated =
        inTenant(
            academyA.tenantId(),
            () -> {
              appJdbc().sql("update student set memo = 'x' where id = ?").param(studentA1).update();
              return appJdbc()
                  .sql("select updated_at > created_at from student where id = ?")
                  .param(studentA1)
                  .query(Boolean.class)
                  .single();
            });
    assertThat(updated).isTrue();
  }

  @Test
  @DisplayName("T11 앱 롤은 감사 로그를 수정할 수 없다")
  void appRoleCannotModifyAuditLog() {
    inTransaction(
        () ->
            appJdbc()
                .sql("insert into audit_log (actor_type, action) values ('SYSTEM', 'TEST')")
                .update());
    assertThatThrownBy(
            () -> inTransaction(() -> appJdbc().sql("update audit_log set action = 'X'").update()))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("permission denied");
  }

  @Test
  @DisplayName("T12 uuidv7()은 시간순으로 정렬된다")
  void uuidv7IsTimeOrdered() {
    boolean ordered =
        platformDb
            .jdbc()
            .sql(
                "select a < b from (select uuidv7() a) x, lateral (select pg_sleep(0.01), uuidv7() b) y")
            .query(Boolean.class)
            .single();
    assertThat(ordered).isTrue();
  }

  @Test
  @DisplayName("T13 같은 학생의 같은 반 수강료는 기간이 겹치게 등록할 수 없다")
  void overlappingStudentTuitionIsRejected() {
    UUID classGroupId = testData().classGroup(academyA, "중2A반", 300_000);
    inTenant(
        academyA.tenantId(),
        () -> studentTuition(classGroupId, 300_000, 0, LocalDate.of(2026, 3, 1), null));
    // 반과 무관한 항목(특강·교재비)은 여러 개 둘 수 있다
    inTenant(
        academyA.tenantId(), () -> studentTuition(null, 50_000, 0, LocalDate.of(2026, 3, 1), null));
    inTenant(
        academyA.tenantId(), () -> studentTuition(null, 30_000, 0, LocalDate.of(2026, 3, 1), null));
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () -> studentTuition(classGroupId, 280_000, 0, LocalDate.of(2026, 5, 1), null)))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ex_student_tuition_class_period");
  }

  @Test
  @DisplayName("T14 학생 개별 할인은 수강료보다 클 수 없고 시작 월은 1일이다")
  void studentTuitionAmountChecks() {
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () -> studentTuition(null, 100_000, 120_000, LocalDate.of(2026, 3, 1), null)))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(
            () ->
                inTenant(
                    academyA.tenantId(),
                    () -> studentTuition(null, 100_000, 0, LocalDate.of(2026, 3, 15), null)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private long countStudents() {
    return appJdbc().sql("select count(*) from student").query(Long.class).single();
  }

  private int enroll(UUID classGroupId, LocalDate start, LocalDate end) {
    return appJdbc()
        .sql(
            """
            insert into enrollment (tenant_id, student_id, class_group_id, start_date, end_date)
            values (?, ?, ?, ?, ?)
            """)
        .params(academyA.tenantId(), studentA1, classGroupId, start, end)
        .update();
  }

  private int studentTuition(
      UUID classGroupId, long amount, long discount, LocalDate startMonth, LocalDate endMonth) {
    return appJdbc()
        .sql(
            """
            insert into student_tuition (tenant_id, student_id, class_group_id, name, amount, discount_amount,
                                         start_month, end_month)
            values (?, ?, ?, '수강료', ?, ?, ?, ?)
            """)
        .params(
            academyA.tenantId(), studentA1, classGroupId, amount, discount, startMonth, endMonth)
        .update();
  }

  private int monthlyInvoice(String invoiceNo) {
    return appJdbc()
        .sql(
            """
            insert into invoice (tenant_id, branch_id, student_id, invoice_no, billing_month, source, title,
                                 gross_amount, discount_amount, total_amount, due_date)
            values (?, ?, ?, ?, ?, 'MONTHLY_BATCH', '3월 수강료', 300000, 30000, 270000, ?)
            """)
        .params(
            academyA.tenantId(),
            academyA.branchId(),
            studentA1,
            invoiceNo,
            LocalDate.of(2026, 3, 1),
            LocalDate.of(2026, 3, 10))
        .update();
  }
}
