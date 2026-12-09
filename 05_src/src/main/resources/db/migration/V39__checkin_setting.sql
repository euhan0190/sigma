-- =====================================================================
-- V39: 출결 설정 (학원 설정 > 출결 설정)
--  - 하원 시 '오늘 학습' 등록: REQUIRED(등록해야 하원) / OPTIONAL(탭만 보임) / OFF(탭 숨김)
--  - 설정이 없으면 REQUIRED (기존 동작)
-- =====================================================================

CREATE TABLE checkin_setting (
    tenant_id          uuid PRIMARY KEY REFERENCES tenant(id),
    study_on_checkout  text NOT NULL DEFAULT 'REQUIRED' CHECK (study_on_checkout IN ('REQUIRED','OPTIONAL','OFF')),
    updated_by         uuid,
    updated_at         timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE checkin_setting IS '출결 설정 (학원 설정 > 출결 설정)';
COMMENT ON COLUMN checkin_setting.study_on_checkout IS '하원 시 오늘 학습 등록: REQUIRED 필수 / OPTIONAL 선택 / OFF 사용 안 함';
ALTER TABLE checkin_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE checkin_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON checkin_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
