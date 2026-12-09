-- =====================================================================
-- V30: 학원 설정 > UI 관리
--  - 학원마다 메뉴 배치(좌측·상단·상단+좌측), 메뉴 표시·순서·이름, 색상 테마, 글자 크기·밀도·모서리·애니메이션, 시작 화면을 정한다
--  - 값의 모양은 화면(api/uiSettings.ts)과 서버(UiSettingsController)가 검사하고, DB는 JSON 한 덩어리로 저장한다
--  - 행이 없으면 기본 UI (좌측 메뉴, 기본 색)
-- =====================================================================

CREATE TABLE tenant_ui_setting (
    tenant_id       uuid PRIMARY KEY REFERENCES tenant(id),
    settings        jsonb NOT NULL,
    updated_by      uuid,
    updated_at      timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_ui_setting IS '학원 UI 설정 (메뉴 배치·표시·테마 등, 학원 직원 모두에게 적용)';

ALTER TABLE tenant_ui_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_ui_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_ui_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
