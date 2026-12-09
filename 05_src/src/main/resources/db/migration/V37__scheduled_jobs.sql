-- =====================================================================
-- V37: 자동 배치 (FR-AC-061 자동 청구, FR-AC-064 자동 미납 안내, FR-PA-024 감사 로그 파티션)
--  - billing_automation: 학원 설정 > 수납 알림의 자동 청구·자동 미납 안내
--  - job_run: 배치 실행 기록. (job, run_key) 를 먼저 잡은 서버 한 대만 실행한다 (ShedLock 대신)
--  - ensure_audit_log_partition: 감사 로그 월 파티션을 미리 만든다 (플랫폼 롤은 테이블 소유자가 아니므로 SECURITY DEFINER)
-- =====================================================================

CREATE TABLE billing_automation (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    auto_invoice        boolean  NOT NULL DEFAULT false,
    invoice_day         smallint NOT NULL DEFAULT 1  CHECK (invoice_day BETWEEN 1 AND 28),
    target_month        text     NOT NULL DEFAULT 'CURRENT' CHECK (target_month IN ('CURRENT','NEXT')),
    due_days            smallint NOT NULL DEFAULT 7  CHECK (due_days BETWEEN 0 AND 60),
    send_on_create      boolean  NOT NULL DEFAULT true,
    auto_remind         boolean  NOT NULL DEFAULT false,
    remind_after_days   smallint NOT NULL DEFAULT 3  CHECK (remind_after_days BETWEEN 1 AND 60),
    remind_every_days   smallint NOT NULL DEFAULT 7  CHECK (remind_every_days BETWEEN 1 AND 30),
    last_invoice_run    date,
    last_remind_run     date,
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE billing_automation IS '자동 청구(매월 지정일)·자동 미납 안내(기한 N일 경과, M일마다) 설정';

ALTER TABLE billing_automation ENABLE ROW LEVEL SECURITY;
ALTER TABLE billing_automation FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON billing_automation
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

CREATE TABLE job_run (
    job          text        NOT NULL,
    run_key      text        NOT NULL,              -- 보통 실행 날짜 (YYYY-MM-DD)
    status       text        NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING','DONE','FAILED')),
    started_at   timestamptz NOT NULL DEFAULT now(),
    finished_at  timestamptz,
    detail       jsonb,
    PRIMARY KEY (job, run_key)
);
COMMENT ON TABLE job_run IS '배치 실행 기록 (중복 실행 방지·운영 확인)';
REVOKE ALL ON job_run FROM sigma_app;

-- 감사 로그 월 파티션: audit_log_YYYYMM. 기본 파티션에 그 달 행이 이미 있으면 만들지 않는다(옮기지 않음)
CREATE OR REPLACE FUNCTION ensure_audit_log_partition(p_month date)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_start date := date_trunc('month', p_month)::date;
    v_end   date := (date_trunc('month', p_month) + interval '1 month')::date;
    v_name  text := 'audit_log_' || to_char(v_start, 'YYYYMM');
BEGIN
    IF to_regclass(v_name) IS NOT NULL THEN
        RETURN false;
    END IF;
    IF EXISTS (SELECT 1 FROM audit_log_default WHERE created_at >= v_start AND created_at < v_end) THEN
        RETURN false;
    END IF;
    EXECUTE format('CREATE TABLE %I PARTITION OF audit_log FOR VALUES FROM (%L) TO (%L)', v_name, v_start, v_end);
    RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION ensure_audit_log_partition(date) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ensure_audit_log_partition(date) TO sigma_platform;
