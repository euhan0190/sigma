-- =====================================================================
-- V20: AI 학습지 (문제 자동 생성 → 학생에게 보내기 → 포털 제출 → 채점)
--  플랫폼(운영 콘솔, RLS 없음 · sigma_app 접근 불가)
--   - llm_setting           : 지금 쓰는 AI 공급자 (한 줄)
--   - llm_provider_setting  : 공급자별 API 키(암호화)·모델·사용 여부
--   - llm_usage_log         : AI 호출 기록 (학원별 사용량·과금 근거)
--   - llm_plan_quota        : 요금제별 월 포함 토큰·초과 정책
--   - llm_tenant_quota      : 학원별 예외 (null = 요금제 값)
--  학원(RLS)
--   - curriculum_unit, worksheet, worksheet_question, worksheet_assignment, worksheet_answer, learning_file
-- =====================================================================

-- ---------------------------------------------------------------------
-- 플랫폼: AI 연동 설정
-- ---------------------------------------------------------------------
CREATE TABLE llm_setting (
    id                  smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    active_provider     text CHECK (active_provider IN ('CLAUDE','OPENAI','GEMINI','DEEPSEEK')),
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
INSERT INTO llm_setting (id) VALUES (1);
COMMENT ON TABLE llm_setting IS '지금 쓰는 AI(LLM) 공급자 (한 줄, null = AI 끔)';

CREATE TABLE llm_provider_setting (
    provider            text PRIMARY KEY CHECK (provider IN ('CLAUDE','OPENAI','GEMINI','DEEPSEEK')),
    enabled             boolean NOT NULL DEFAULT false,
    model               text NOT NULL,
    base_url            text,
    api_key_enc         bytea,
    api_key_last4       text,
    api_key_updated_at  timestamptz,
    last_tested_at      timestamptz,
    last_test_ok        boolean,
    last_test_message   text,
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
INSERT INTO llm_provider_setting (provider, model) VALUES
    ('CLAUDE',   'claude-opus-5-5'),
    ('OPENAI',   'gpt-4.1'),
    ('GEMINI',   'gemini-2.5-flash'),
    ('DEEPSEEK', 'deepseek-chat');
COMMENT ON TABLE llm_provider_setting IS 'AI 공급자별 API 키(PiiCipher 암호화)·모델';

CREATE TABLE llm_usage_log (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    created_at          timestamptz NOT NULL DEFAULT now(),
    tenant_id           uuid REFERENCES tenant(id),
    provider            text NOT NULL,
    model               text NOT NULL,
    purpose             text NOT NULL,
    ok                  boolean NOT NULL,
    input_tokens        integer NOT NULL DEFAULT 0,
    output_tokens       integer NOT NULL DEFAULT 0,
    message             text,
    key_source          text NOT NULL DEFAULT 'PLATFORM' CHECK (key_source IN ('PLATFORM','TENANT'))
);
CREATE INDEX ix_llm_usage_tenant ON llm_usage_log (tenant_id, created_at DESC);
CREATE INDEX ix_llm_usage_created ON llm_usage_log (created_at DESC);
COMMENT ON TABLE llm_usage_log IS 'AI 호출 기록 — 학원별 월 사용량·초과 과금 근거';

CREATE TABLE llm_plan_quota (
    plan_id             uuid PRIMARY KEY REFERENCES plan(id),
    ai_enabled          boolean NOT NULL DEFAULT true,
    included_tokens     bigint CHECK (included_tokens >= 0),            -- NULL = 무제한
    overage_policy      text NOT NULL DEFAULT 'BLOCK' CHECK (overage_policy IN ('BLOCK','CHARGE')),
    overage_price_per_1k numeric(10,2) NOT NULL DEFAULT 0 CHECK (overage_price_per_1k >= 0),
    overage_cap_tokens  bigint CHECK (overage_cap_tokens >= 0),         -- NULL = 상한 없음 (CHARGE일 때)
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
INSERT INTO llm_plan_quota (plan_id, ai_enabled, included_tokens, overage_policy, overage_price_per_1k, overage_cap_tokens)
SELECT id,
       true,
       CASE code WHEN 'BASIC' THEN 200000 WHEN 'STANDARD' THEN 1000000 WHEN 'PREMIUM' THEN 5000000 ELSE 200000 END,
       CASE code WHEN 'BASIC' THEN 'BLOCK' ELSE 'CHARGE' END,
       CASE code WHEN 'STANDARD' THEN 30 WHEN 'PREMIUM' THEN 20 ELSE 0 END,
       CASE code WHEN 'STANDARD' THEN 2000000 ELSE NULL END
  FROM plan;
COMMENT ON TABLE llm_plan_quota IS '요금제별 AI 월 포함 토큰·초과 정책';

CREATE TABLE llm_tenant_quota (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    ai_enabled          boolean,
    included_tokens     bigint CHECK (included_tokens >= 0),
    overage_policy      text CHECK (overage_policy IN ('BLOCK','CHARGE')),
    overage_price_per_1k numeric(10,2) CHECK (overage_price_per_1k >= 0),
    overage_cap_tokens  bigint CHECK (overage_cap_tokens >= 0),
    memo                text,
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE llm_tenant_quota IS '학원별 AI 한도 예외 (항목이 NULL이면 요금제 값)';

REVOKE ALL ON llm_setting, llm_provider_setting, llm_usage_log, llm_plan_quota, llm_tenant_quota FROM sigma_app;

-- ---------------------------------------------------------------------
-- 학원: 학원 자체 AI 키 (학원 설정 > AI 연동). 있으면 운영사 키보다 먼저 쓰고, 운영사 한도·과금은 적용하지 않는다
-- ---------------------------------------------------------------------
CREATE TABLE tenant_llm_setting (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    active_provider     text CHECK (active_provider IN ('CLAUDE','OPENAI','GEMINI','DEEPSEEK')),
    use_shared          boolean NOT NULL DEFAULT true,   -- 학원 키가 없을 때 운영사 공용 키를 쓸지
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_llm_setting IS '학원이 쓰는 자체 AI 공급자 (없으면 운영사 공용 키)';

CREATE TABLE tenant_llm_provider (
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    provider            text NOT NULL CHECK (provider IN ('CLAUDE','OPENAI','GEMINI','DEEPSEEK')),
    enabled             boolean NOT NULL DEFAULT false,
    model               text,
    base_url            text,
    api_key_enc         bytea,
    api_key_last4       text,
    api_key_updated_at  timestamptz,
    last_tested_at      timestamptz,
    last_test_ok        boolean,
    last_test_message   text,
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, provider)
);
COMMENT ON TABLE tenant_llm_provider IS '학원 자체 AI 공급자 키(PiiCipher 암호화)·모델';

ALTER TABLE tenant_llm_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_llm_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_llm_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE tenant_llm_provider ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_llm_provider FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_llm_provider
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- ---------------------------------------------------------------------
-- 학원: 교과과정·학습지
-- ---------------------------------------------------------------------
CREATE TABLE curriculum_unit (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    subject_id          uuid NOT NULL,
    grade               text NOT NULL,
    sort_order          int NOT NULL DEFAULT 0,
    title               text NOT NULL,
    description         text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, subject_id) REFERENCES subject(tenant_id, id)
);
CREATE INDEX ix_curriculum_unit_subject ON curriculum_unit (tenant_id, subject_id, grade, sort_order);
COMMENT ON TABLE curriculum_unit IS '과목·학년별 교과과정 단원 (AI 문제 생성의 범위)';

CREATE TABLE learning_file (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    owner_type          text NOT NULL CHECK (owner_type IN ('WORKSHEET_SOURCE','SUBMISSION')),
    owner_id            uuid,
    file_name           text NOT NULL,
    content_type        text NOT NULL,
    size_bytes          bigint NOT NULL,
    data                bytea NOT NULL,
    created_by_user     uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);
CREATE INDEX ix_learning_file_owner ON learning_file (tenant_id, owner_type, owner_id);
COMMENT ON TABLE learning_file IS '학습 첨부 파일 (학습지 원본, 학생 제출 사진)';

CREATE TABLE worksheet (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    title               text NOT NULL,
    subject_id          uuid NOT NULL,
    grade               text NOT NULL,
    level               text NOT NULL CHECK (level IN ('EASY','MEDIUM','HARD','MIXED')),
    source              text NOT NULL CHECK (source IN ('CURRICULUM','FILE')),
    source_file_id      uuid,
    unit_ids            uuid[] NOT NULL DEFAULT '{}',
    instructions        text,
    provider            text,
    model               text,
    created_by          uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, subject_id) REFERENCES subject(tenant_id, id)
);
CREATE INDEX ix_worksheet_created ON worksheet (tenant_id, created_at DESC);
COMMENT ON TABLE worksheet IS 'AI로 만든 학습지 (문항 묶음)';

CREATE TABLE worksheet_question (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    worksheet_id        uuid NOT NULL,
    no                  int NOT NULL,
    type                text NOT NULL CHECK (type IN ('MULTIPLE_CHOICE','SHORT_ANSWER','ESSAY')),
    stem                text NOT NULL,
    choices             jsonb,
    answer              text NOT NULL DEFAULT '',
    explanation         text,
    level               text CHECK (level IN ('EASY','MEDIUM','HARD')),
    points              int NOT NULL DEFAULT 1 CHECK (points BETWEEN 0 AND 100),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, worksheet_id) REFERENCES worksheet(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_worksheet_question ON worksheet_question (tenant_id, worksheet_id, no);

CREATE TABLE worksheet_assignment (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    worksheet_id        uuid NOT NULL,
    student_id          uuid NOT NULL,
    answer_mode         text NOT NULL CHECK (answer_mode IN ('TEXT','IMAGE')),
    status              text NOT NULL DEFAULT 'SENT' CHECK (status IN ('SENT','SUBMITTED','GRADED')),
    sent_by             uuid,
    sent_at             timestamptz NOT NULL DEFAULT now(),
    due_on              date,
    submitted_at        timestamptz,
    submitted_by_user   uuid,
    graded_at           timestamptz,
    graded_by           uuid,
    score               numeric(8,2),
    max_score           numeric(8,2),
    auto_graded         boolean NOT NULL DEFAULT false,
    feedback            text,
    UNIQUE (tenant_id, id),
    UNIQUE (worksheet_id, student_id),
    FOREIGN KEY (tenant_id, worksheet_id) REFERENCES worksheet(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_worksheet_assignment_student ON worksheet_assignment (tenant_id, student_id, sent_at DESC);
CREATE INDEX ix_worksheet_assignment_status ON worksheet_assignment (tenant_id, status, submitted_at DESC);
COMMENT ON TABLE worksheet_assignment IS '학습지를 학생에게 보낸 기록·제출·채점';

CREATE TABLE worksheet_answer (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    assignment_id       uuid NOT NULL,
    question_id         uuid NOT NULL,
    answer_text         text,
    is_correct          boolean,
    score               numeric(8,2),
    UNIQUE (assignment_id, question_id),
    FOREIGN KEY (tenant_id, assignment_id) REFERENCES worksheet_assignment(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, question_id) REFERENCES worksheet_question(tenant_id, id) ON DELETE CASCADE
);

-- RLS: 학원 테이블
ALTER TABLE curriculum_unit ENABLE ROW LEVEL SECURITY;
ALTER TABLE curriculum_unit FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON curriculum_unit
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE learning_file ENABLE ROW LEVEL SECURITY;
ALTER TABLE learning_file FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON learning_file
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE worksheet ENABLE ROW LEVEL SECURITY;
ALTER TABLE worksheet FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON worksheet
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE worksheet_question ENABLE ROW LEVEL SECURITY;
ALTER TABLE worksheet_question FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON worksheet_question
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE worksheet_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE worksheet_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON worksheet_assignment
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE worksheet_answer ENABLE ROW LEVEL SECURITY;
ALTER TABLE worksheet_answer FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON worksheet_answer
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
