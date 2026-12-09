-- =====================================================================
-- V24: 학원 일정 (월별 일정표)
--  - 학원에서 쓰던 엑셀 '월별일정표'(방학·시험기간·특강·행사·현금영수증 같은 업무)와 '모의고사 일정'을 옮긴다
--  - 하루 또는 기간(starts_on~ends_on) 일정. target 으로 대상 반·학년을 적는다 (예: 월수금반, 중3, 고등)
-- =====================================================================

CREATE TABLE academy_event (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    starts_on           date NOT NULL,
    ends_on             date NOT NULL,
    title               text NOT NULL,
    category            text NOT NULL DEFAULT 'EVENT'
                        CHECK (category IN ('HOLIDAY','CLOSED','EXAM','EVENT','TASK','ETC')),
    target              text,                                  -- 대상 (없으면 전체)
    memo                text,
    created_by          uuid REFERENCES user_account(id),
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (ends_on >= starts_on)
);
CREATE INDEX ix_academy_event_date ON academy_event (tenant_id, starts_on, ends_on);
COMMENT ON TABLE academy_event IS '학원 일정 (월별 일정표)';
COMMENT ON COLUMN academy_event.category IS 'HOLIDAY 공휴일 · CLOSED 휴원/방학 · EXAM 시험 · EVENT 행사/특강 · TASK 업무 · ETC 기타';

ALTER TABLE academy_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE academy_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON academy_event
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
