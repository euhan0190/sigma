package com.sigma.shared.jobs;

import com.sigma.shared.db.PlatformDb;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 매일 한 번 하는 정리 작업.
 *
 * <ul>
 *   <li>감사 로그 다음 달·다다음 달 파티션 생성 (FR-PA-024, T-009)
 *   <li>24시간 지난 멱등 키 삭제 (API 규약 4.5)
 *   <li>90일 지난 배치 실행 기록 삭제
 * </ul>
 */
@Component
public class MaintenanceJob {

  static final String JOB = "maintenance";
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  private final PlatformDb db;
  private final JobRuns runs;

  public MaintenanceJob(PlatformDb db, JobRuns runs) {
    this.db = db;
    this.runs = runs;
  }

  /** 오늘 몫을 아직 안 했으면 한다. 결과 요약을 돌려준다(이미 했으면 null) */
  public Map<String, Object> runFor(LocalDate today) {
    String key = today.toString();
    if (!runs.claim(JOB, key)) {
      return null;
    }
    try {
      Map<String, Object> detail = new LinkedHashMap<>();
      int partitions = 0;
      for (int i = 1; i <= 2; i++) {
        Boolean created =
            db.jdbc()
                .sql("select ensure_audit_log_partition(?)")
                .param(today.withDayOfMonth(1).plusMonths(i))
                .query(Boolean.class)
                .single();
        partitions += Boolean.TRUE.equals(created) ? 1 : 0;
      }
      detail.put("auditPartitionsCreated", partitions);
      detail.put(
          "idempotencyKeysDeleted",
          db.jdbc()
              .sql("delete from idempotency_key where created_at < now() - interval '24 hours'")
              .update());
      detail.put(
          "jobRunsDeleted",
          db.jdbc()
              .sql("delete from job_run where started_at < now() - interval '90 days'")
              .update());
      runs.finish(JOB, key, detail);
      return detail;
    } catch (RuntimeException ex) {
      runs.fail(JOB, key, ex);
      throw ex;
    }
  }

  @Component
  @ConditionalOnProperty(name = "sigma.jobs.enabled", havingValue = "true", matchIfMissing = true)
  static class Schedule {
    private final MaintenanceJob job;

    Schedule(MaintenanceJob job) {
      this.job = job;
    }

    /** 매시 15분. 서버가 꺼져 있던 날도 켜지는 대로 그날 몫을 한다 */
    @Scheduled(cron = "0 15 * * * *", zone = "Asia/Seoul")
    void run() {
      try {
        job.runFor(LocalDate.now(KST));
      } catch (RuntimeException ignored) {
        // JobRuns.fail에서 기록했다. 다음 시각에 다시 시도한다
      }
    }
  }
}
