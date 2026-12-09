-- =====================================================================
-- V32: AI 에이전트 학생 리포트 작성 지침 (학원 설정 > AI 에이전트)
--  - 학원이 학생별 리포트의 구성·문체 지침을 직접 고친다. NULL = 기본 지침(AcademyAgentController.DEFAULT_REPORT_PROMPT)
--  - tenant_agent_setting 행이 리포트 지침만 바꾼 학원에도 생기므로, 빠른 질문을 바꿨는지는 presets_customized로만 판단한다
-- =====================================================================

ALTER TABLE tenant_agent_setting ADD COLUMN report_prompt text;
ALTER TABLE tenant_agent_setting ALTER COLUMN presets_customized SET DEFAULT false;
COMMENT ON COLUMN tenant_agent_setting.report_prompt IS '학생 리포트 작성 지침 (NULL = 기본 지침)';
