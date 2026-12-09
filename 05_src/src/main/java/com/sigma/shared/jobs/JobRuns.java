package com.sigma.shared.jobs;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.security.CurrentUser;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 배치 공통부: 실행 기록({@code job_run})으로 여러 서버 중 한 대만 실행하게 하고, 학원 목록·시스템 실행 주체를 준다.
 *
 * <ul>
 *   <li>{@link #claim}: 같은 (job, runKey)는 한 번만 잡힌다. 실패했거나 2시간 넘게 끝나지 않은 실행은 다시 잡을 수 있다
 *   <li>학원별 처리는 각 모듈이 {@code TenantContext}로 바인딩해 학원 롤(RLS)로 한다
 * </ul>
 */
@Component
public class JobRuns {

  private static final Logger log = LoggerFactory.getLogger(JobRuns.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  static final Duration STALE = Duration.ofHours(2);

  private final PlatformDb db;

  public JobRuns(PlatformDb db) {
    this.db = db;
  }

  /** 이번 실행을 잡았으면 true. 다른 서버가 이미 했거나 하는 중이면 false */
  public boolean claim(String job, String runKey) {
    return db.jdbc()
            .sql(
                """
                insert into job_run (job, run_key) values (?, ?)
                on conflict (job, run_key) do update set status = 'RUNNING', started_at = now(), finished_at = null, detail = null
                 where job_run.status = 'FAILED'
                    or (job_run.status = 'RUNNING' and job_run.started_at < now() - make_interval(mins => ?))
                """)
            .params(job, runKey, (int) STALE.toMinutes())
            .update()
        == 1;
  }

  public void finish(String job, String runKey, Map<String, ?> detail) {
    end(job, runKey, "DONE", detail);
  }

  /** 실패로 남긴다. 다음 실행 때(보통 1시간 뒤) 다시 시도된다 */
  public void fail(String job, String runKey, Throwable error) {
    log.error("배치 실패: {} {}", job, runKey, error);
    end(job, runKey, "FAILED", Map.of("error", String.valueOf(error.getMessage())));
  }

  private void end(String job, String runKey, String status, Map<String, ?> detail) {
    db.jdbc()
        .sql(
            "update job_run set status = ?, finished_at = now(), detail = ?::jsonb where job = ? and run_key = ?")
        .params(status, detail == null ? null : JSON.writeValueAsString(detail), job, runKey)
        .update();
  }

  /** 배치 대상 학원: 체험·이용 중·결제 확인 필요. 정지(읽기 전용)·해지 학원은 뺀다 */
  public List<UUID> activeTenants() {
    return db.jdbc()
        .sql("select id from tenant where status in ('TRIAL', 'ACTIVE', 'PAST_DUE') order by id")
        .query(UUID.class)
        .list();
  }

  /** 배치가 학원 이름으로 일할 때의 실행 주체: 그 학원 원장. 청구서 작성자·메시지 요청자로 남는다. 원장이 없으면 비어 있다. */
  public Optional<CurrentUser> ownerOf(UUID tenantId) {
    return db
        .jdbc()
        .sql(
            """
            select m.user_id, m.id, r.code, r.data_scope from tenant_member m join tenant_role r on r.id = m.role_id
             where m.tenant_id = ? and r.code = 'OWNER' and m.status = 'ACTIVE' order by m.created_at limit 1
            """)
        .param(tenantId)
        .query()
        .listOfRows()
        .stream()
        .findFirst()
        .map(
            r ->
                new CurrentUser(
                    (UUID) r.get("user_id"),
                    tenantId,
                    (UUID) r.get("id"),
                    (String) r.get("code"),
                    (String) r.get("data_scope"),
                    null));
  }
}
