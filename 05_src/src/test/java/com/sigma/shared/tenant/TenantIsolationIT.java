package com.sigma.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 테넌트 격리 자동 검증 (T-006, NFR-TEN-003).
 *
 * <p>테이블 목록을 DB 카탈로그에서 읽으므로, 이후 마이그레이션으로 테이블을 추가해도 별도 등록 없이 검사 대상이 된다. 새 테이블이 규칙을 지키지 않으면 이 테스트가
 * 실패한다.
 */
class TenantIsolationIT extends IntegrationTestSupport {

  /** tenant_id가 NULL일 수 있는(플랫폼 작업 포함) 테이블. RLS 대신 앱 롤 권한으로 보호한다. */
  private static final Set<String> RLS_EXEMPT =
      Set.of(
          "audit_log",
          "outbox_event",
          // AI 사용 기록·학원별 한도: 운영 콘솔 데이터 (sigma_app 권한 회수)
          "llm_usage_log",
          "llm_tenant_quota");

  @Test
  @DisplayName("모든 테넌트 테이블은 tenant_id NOT NULL + FORCE RLS + tenant_isolation 정책을 가진다")
  void everyTenantTableIsProtectedByRls() {
    List<String> violations = new ArrayList<>();
    for (String table : tenantTables()) {
      if (RLS_EXEMPT.contains(table)) {
        continue;
      }
      Map<String, Object> meta =
          platformDb
              .jdbc()
              .sql(
                  """
                  select c.relrowsecurity as rls, c.relforcerowsecurity as forced, a.attnotnull as not_null
                    from pg_class c
                    join pg_attribute a on a.attrelid = c.oid and a.attname = 'tenant_id'
                   where c.oid = ('public.' || ?)::regclass
                  """)
              .param(table)
              .query()
              .singleRow();
      if (!(Boolean) meta.get("not_null")) {
        violations.add(table + ": tenant_id가 NULL을 허용함");
      }
      if (!(Boolean) meta.get("rls") || !(Boolean) meta.get("forced")) {
        violations.add(table + ": RLS가 켜져 있지 않거나 FORCE가 아님");
      }
      List<Map<String, Object>> policies =
          platformDb
              .jdbc()
              .sql(
                  """
                  select cmd, qual, with_check from pg_policies
                   where schemaname = 'public' and tablename = ? and policyname = 'tenant_isolation'
                  """)
              .param(table)
              .query()
              .listOfRows();
      if (policies.size() != 1) {
        violations.add(table + ": tenant_isolation 정책이 없음");
        continue;
      }
      Map<String, Object> policy = policies.getFirst();
      if (!"ALL".equals(policy.get("cmd"))
          || !String.valueOf(policy.get("qual")).contains("current_setting('app.tenant_id'")
          || !String.valueOf(policy.get("with_check"))
              .contains("current_setting('app.tenant_id'")) {
        violations.add(table + ": 정책 조건이 app.tenant_id 기준이 아님 → " + policy);
      }
    }
    assertThat(violations).isEmpty();
  }

  @Test
  @DisplayName("테넌트 테이블 사이의 FK는 (tenant_id, id) 복합 FK다")
  void foreignKeysBetweenTenantTablesIncludeTenantId() {
    List<String> violations =
        platformDb
            .jdbc()
            .sql(
                """
                select con.conname || ' (' || child.relname || ' → ' || parent.relname || ')'
                  from pg_constraint con
                  join pg_class child  on child.oid  = con.conrelid
                  join pg_class parent on parent.oid = con.confrelid
                 where con.contype = 'f'
                   and child.relnamespace = 'public'::regnamespace
                   and exists (select 1 from pg_attribute where attrelid = child.oid  and attname = 'tenant_id')
                   and exists (select 1 from pg_attribute where attrelid = parent.oid and attname = 'tenant_id')
                   and not exists (
                         select 1 from unnest(con.conkey) k
                           join pg_attribute a on a.attrelid = con.conrelid and a.attnum = k
                          where a.attname = 'tenant_id')
                 order by 1
                """)
            .query(String.class)
            .list();
    assertThat(violations).isEmpty();
  }

  @Test
  @DisplayName("DB 롤: sigma_app은 RLS를 우회할 수 없고 테이블 소유자가 아니다")
  void databaseRolesAreSeparated() {
    Map<String, Object> app = role("sigma_app");
    Map<String, Object> platform = role("sigma_platform");
    long ownedByAppRoles =
        platformDb
            .jdbc()
            .sql(
                """
                select count(*) from pg_class c join pg_roles r on r.oid = c.relowner
                 where c.relnamespace = 'public'::regnamespace
                   and r.rolname in ('sigma_app', 'sigma_platform')
                """)
            .query(Long.class)
            .single();

    assertThat(app).containsEntry("rolsuper", false).containsEntry("rolbypassrls", false);
    assertThat(platform).containsEntry("rolsuper", false).containsEntry("rolbypassrls", true);
    assertThat(ownedByAppRoles).isZero();
  }

  @Test
  @DisplayName("모든 RLS 테이블에서 다른 학원 행은 0건, 컨텍스트가 없으면 전체 0건이다")
  void noTableLeaksRowsAcrossTenants() {
    Academy a = testData().academy("격리A");
    Academy b = testData().academy("격리B");
    testData().student(a, "1", "가");
    testData().student(b, "1", "나");
    testData().classGroup(a, "A반", 100_000);
    testData().classGroup(b, "B반", 100_000);

    List<String> rlsTables =
        tenantTables().stream().filter(table -> !RLS_EXEMPT.contains(table)).toList();
    List<String> leaks = new ArrayList<>();
    inTenant(
        a.tenantId(),
        () -> {
          for (String table : rlsTables) {
            long foreign =
                appJdbc()
                    .sql("select count(*) from public.\"" + table + "\" where tenant_id <> ?")
                    .param(a.tenantId())
                    .query(Long.class)
                    .single();
            if (foreign > 0) {
              leaks.add(table + ": 다른 학원 행 " + foreign + "건 노출");
            }
          }
          return null;
        });
    inTransaction(
        () -> {
          for (String table : rlsTables) {
            long visible =
                appJdbc()
                    .sql("select count(*) from public.\"" + table + "\"")
                    .query(Long.class)
                    .single();
            if (visible > 0) {
              leaks.add(table + ": 컨텍스트 없이 " + visible + "건 노출");
            }
          }
          return null;
        });
    long ownStudents =
        inTenant(
            a.tenantId(),
            () -> appJdbc().sql("select count(*) from student").query(Long.class).single());

    assertThat(leaks).isEmpty();
    assertThat(ownStudents).isEqualTo(1);
  }

  private List<String> tenantTables() {
    return platformDb
        .jdbc()
        .sql(
            """
            select c.relname
              from pg_class c
              join pg_attribute a on a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped
             where c.relnamespace = 'public'::regnamespace
               and c.relkind in ('r', 'p')
               and not c.relispartition
             order by 1
            """)
        .query(String.class)
        .list();
  }

  private Map<String, Object> role(String name) {
    return platformDb
        .jdbc()
        .sql("select rolsuper, rolbypassrls from pg_roles where rolname = ?")
        .param(name)
        .query()
        .singleRow();
  }
}
