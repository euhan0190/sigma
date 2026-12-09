package com.sigma.support;

import com.sigma.shared.db.PlatformDb;
import java.time.LocalDate;
import java.util.UUID;

/** 테스트 데이터 생성. RLS를 우회하는 플랫폼 롤로 넣으므로 테스트마다 새 학원을 만들어 서로 간섭하지 않게 한다. */
public final class TestData {

  public record Academy(UUID tenantId, UUID branchId) {}

  private final PlatformDb db;

  TestData(PlatformDb db) {
    this.db = db;
  }

  public Academy academy(String name) {
    UUID ownerId =
        db.jdbc()
            .sql("insert into user_account (login_id, name) values (?, ?) returning id")
            .params("owner-" + UUID.randomUUID(), name + " 원장")
            .query(UUID.class)
            .single();
    UUID tenantId =
        db.jdbc()
            .sql("insert into tenant (name, owner_user_id) values (?, ?) returning id")
            .params(name, ownerId)
            .query(UUID.class)
            .single();
    UUID branchId =
        db.jdbc()
            .sql(
                "insert into branch (tenant_id, name, is_default) values (?, ?, true) returning id")
            .params(tenantId, name + " 본점")
            .query(UUID.class)
            .single();
    return new Academy(tenantId, branchId);
  }

  public UUID student(Academy academy, String studentNo, String name) {
    return db.jdbc()
        .sql(
            """
            insert into student (tenant_id, branch_id, student_no, name)
            values (?, ?, ?, ?) returning id
            """)
        .params(academy.tenantId(), academy.branchId(), studentNo, name)
        .query(UUID.class)
        .single();
  }

  /** 과목 → 과정 → 반을 만들고 반 ID를 돌려준다. */
  public UUID classGroup(Academy academy, String name, long tuition) {
    UUID subjectId =
        db.jdbc()
            .sql("insert into subject (tenant_id, name) values (?, ?) returning id")
            .params(academy.tenantId(), "과목-" + UUID.randomUUID())
            .query(UUID.class)
            .single();
    UUID courseId =
        db.jdbc()
            .sql("insert into course (tenant_id, subject_id, name) values (?, ?, ?) returning id")
            .params(academy.tenantId(), subjectId, name + " 과정")
            .query(UUID.class)
            .single();
    return db.jdbc()
        .sql(
            """
            insert into class_group (tenant_id, branch_id, course_id, name, start_date, tuition_amount)
            values (?, ?, ?, ?, ?, ?) returning id
            """)
        .params(
            academy.tenantId(),
            academy.branchId(),
            courseId,
            name,
            LocalDate.of(2026, 3, 1),
            tuition)
        .query(UUID.class)
        .single();
  }
}
