-- =====================================================================
-- V25: 오늘 학습 기록 (출결 체크 > 오늘 학습)
--  - 문제집(workbook): 진도 항목을 어떤 교재로 공부했는지 고른다 (예: 교과서, 우공비, 쎈수학, RPM)
--  - student_lesson_progress 는 진도 항목별 '현재 상태'(진행중·완료, 마지막 문제집·날짜)
--  - study_log 는 날짜별 기록 (학생 학습 리포트의 근거). 같은 날 같은 항목은 한 줄
-- =====================================================================

CREATE TABLE workbook (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    name                text NOT NULL,
    sort_order          int NOT NULL DEFAULT 0,
    active              boolean NOT NULL DEFAULT true,
    created_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, name)
);
COMMENT ON TABLE workbook IS '문제집·교재 (오늘 학습 기록에서 고른다)';

ALTER TABLE student_lesson_progress
    ADD COLUMN status       text NOT NULL DEFAULT 'DONE' CHECK (status IN ('IN_PROGRESS','DONE')),
    ADD COLUMN workbook_id  uuid,
    ADD FOREIGN KEY (tenant_id, workbook_id) REFERENCES workbook(tenant_id, id) ON DELETE SET NULL (workbook_id);
COMMENT ON COLUMN student_lesson_progress.status IS 'IN_PROGRESS 진행중 · DONE 완료 (done_on = 마지막으로 공부한 날)';

CREATE TABLE study_log (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    lesson_id           uuid NOT NULL,                         -- 진도 항목 (curriculum_lesson)
    studied_on          date NOT NULL,
    workbook_id         uuid,
    status              text NOT NULL CHECK (status IN ('IN_PROGRESS','DONE')),
    note                text,
    class_lesson_id     uuid,                                  -- 기록한 수업 회차 (출결 체크 화면에서)
    recorded_by         uuid REFERENCES user_account(id),
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, student_id, lesson_id, studied_on),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, lesson_id) REFERENCES curriculum_lesson(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, workbook_id) REFERENCES workbook(tenant_id, id) ON DELETE SET NULL (workbook_id),
    FOREIGN KEY (tenant_id, class_lesson_id) REFERENCES lesson(tenant_id, id) ON DELETE SET NULL (class_lesson_id)
);
CREATE INDEX ix_study_log_student ON study_log (tenant_id, student_id, studied_on DESC);
COMMENT ON TABLE study_log IS '날짜별 학습 기록 (학생 × 진도 항목 × 날짜, 문제집·진행 상태)';

ALTER TABLE workbook ENABLE ROW LEVEL SECURITY;
ALTER TABLE workbook FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON workbook
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE study_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE study_log FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON study_log
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
