-- =====================================================================
-- V31: AI 에이전트 빠른 질문 (학원 설정 > AI 에이전트)
--  - 학원마다 에이전트 화면 위에 보일 빠른 질문 버튼(이름 + 보낼 질문)과 순서를 정한다
--  - 행이 하나도 없으면 기본 빠른 질문(AgentPresetController.DEFAULTS)을 보여 준다. 저장하면 목록 전체를 바꾼다
-- =====================================================================

CREATE TABLE tenant_agent_preset (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    label           text NOT NULL,
    prompt          text NOT NULL,
    sort_order      int NOT NULL DEFAULT 0,
    updated_by      uuid,
    updated_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_tenant_agent_preset_tenant ON tenant_agent_preset (tenant_id, sort_order);
COMMENT ON TABLE tenant_agent_preset IS 'AI 에이전트 빠른 질문 (학원별 버튼 이름·질문·순서)';

-- 학원 설정을 바꿨는지 (빠른 질문을 모두 지운 경우와 기본값을 구분)
CREATE TABLE tenant_agent_setting (
    tenant_id       uuid PRIMARY KEY REFERENCES tenant(id),
    presets_customized boolean NOT NULL DEFAULT true,
    updated_by      uuid,
    updated_at      timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE tenant_agent_preset ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_agent_preset FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_agent_preset
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE tenant_agent_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_agent_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_agent_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
