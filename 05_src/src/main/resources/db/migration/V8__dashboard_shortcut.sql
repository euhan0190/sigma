-- =====================================================================
-- V8: 대시보드 바로가기 (학원 설정 > 대시보드 바로가기)
--  - 학원마다 대시보드 상단에 보여 줄 바로가기(학생 등록, 출결 체크 등)와 순서·표시 이름을 정한다
--  - 바로가기 종류(code)는 화면의 메뉴 카탈로그(menu ID 기반)가 정하고, DB는 순서와 표시 이름만 저장한다
--  - 설정이 한 번도 없으면 기본 바로가기를 보여 주고, 설정 후 모두 지우면 바로가기를 숨긴다
--    (그래서 '설정함' 여부를 tenant_dashboard_setting 행으로 따로 둔다)
-- =====================================================================

CREATE TABLE tenant_dashboard_setting (
    tenant_id       uuid PRIMARY KEY REFERENCES tenant(id),
    updated_by      uuid,
    updated_at      timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_dashboard_setting IS '대시보드 설정 (행이 있으면 바로가기를 직접 설정한 학원)';

CREATE TABLE dashboard_shortcut (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant_dashboard_setting(tenant_id) ON DELETE CASCADE,
    code            text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,39}$'),   -- 화면 카탈로그의 바로가기 코드
    label           text CHECK (label IS NULL OR char_length(label) BETWEEN 1 AND 20),  -- NULL = 카탈로그 기본 이름
    sort_order      smallint NOT NULL CHECK (sort_order BETWEEN 0 AND 11),
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, sort_order),
    UNIQUE (tenant_id, id)
);
COMMENT ON TABLE dashboard_shortcut IS '대시보드 바로가기 (학원당 최대 12개, sort_order 순)';

ALTER TABLE tenant_dashboard_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_dashboard_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_dashboard_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE dashboard_shortcut ENABLE ROW LEVEL SECURITY;
ALTER TABLE dashboard_shortcut FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON dashboard_shortcut
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
