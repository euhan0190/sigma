-- =====================================================================
-- V23: 학년별 진도표 · 학생별 진도 기록 · 단원평가 성적
--  - 학원에서 쓰던 엑셀 '학년별진도표'(시트 = 학년-학기, 열 = 대단원·중단원·학습내용)를 그대로 옮길 수 있게 한다
--  - curriculum_unit(대단원)에 학기·진도표 이름을 더하고, 그 아래 진도 항목(curriculum_lesson)을 둔다
--  - 엑셀 '학생별 단원평가 성적표'(학생 × 단원 점수, 재시, 성취도평가, 특이사항)를 student_unit_score·student_course_note로 받는다
-- =====================================================================

ALTER TABLE curriculum_unit
    ADD COLUMN semester     smallint CHECK (semester IN (1, 2)),   -- NULL = 학기 구분 없음
    ADD COLUMN course_name  text;                                  -- 진도표(교재) 이름. 예: '초등 3-1', '공통수학 1'
COMMENT ON COLUMN curriculum_unit.semester IS '학기 (1·2). 진도표 시트 단위';
COMMENT ON COLUMN curriculum_unit.course_name IS '진도표 이름 (엑셀 시트 이름). 없으면 학년-학기로 표시';

DROP INDEX ix_curriculum_unit_subject;
CREATE INDEX ix_curriculum_unit_subject ON curriculum_unit (tenant_id, subject_id, grade, semester, sort_order);

-- ---------------------------------------------------------------------
-- 진도 항목: 진도표 한 줄 (중단원 · 학습내용)
-- ---------------------------------------------------------------------
CREATE TABLE curriculum_lesson (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    unit_id             uuid NOT NULL,
    sort_order          int NOT NULL DEFAULT 0,
    section             text,                                  -- 중단원 (없으면 NULL)
    content             text NOT NULL,                         -- 학습내용
    kind                text NOT NULL DEFAULT 'CONCEPT'
                        CHECK (kind IN ('CONCEPT','PRACTICE','REVIEW','PRINT','TEST')),
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, unit_id) REFERENCES curriculum_unit(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_curriculum_lesson_unit ON curriculum_lesson (tenant_id, unit_id, sort_order);
COMMENT ON TABLE curriculum_lesson IS '진도표 항목 (대단원 아래 중단원·학습내용 한 줄)';
COMMENT ON COLUMN curriculum_lesson.kind IS 'CONCEPT 개념 · PRACTICE 익힘책/문제풀이 · REVIEW 단원마무리 · PRINT 프린트물 · TEST 단원테스트';

-- ---------------------------------------------------------------------
-- 학생별 진도: 끝낸 진도 항목
-- ---------------------------------------------------------------------
CREATE TABLE student_lesson_progress (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    lesson_id           uuid NOT NULL,
    done_on             date NOT NULL DEFAULT current_date,
    note                text,
    recorded_by         uuid REFERENCES user_account(id),
    created_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, student_id, lesson_id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, lesson_id) REFERENCES curriculum_lesson(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_student_lesson_progress_lesson ON student_lesson_progress (tenant_id, lesson_id);
COMMENT ON TABLE student_lesson_progress IS '학생별 진도 기록 (끝낸 진도표 항목과 날짜)';

-- ---------------------------------------------------------------------
-- 단원평가: 학생 × 대단원 점수 (엑셀 성적표의 '재시'는 retest)
-- ---------------------------------------------------------------------
CREATE TABLE student_unit_score (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    unit_id             uuid NOT NULL,
    score               numeric(5,1) CHECK (score BETWEEN 0 AND 100),   -- NULL = 점수 없음 (재시 대기 등)
    retest              boolean NOT NULL DEFAULT false,                 -- 재시험 필요
    tested_on           date,
    note                text,
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, student_id, unit_id),
    CHECK (score IS NOT NULL OR retest),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, unit_id) REFERENCES curriculum_unit(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_student_unit_score_unit ON student_unit_score (tenant_id, unit_id);
COMMENT ON TABLE student_unit_score IS '단원평가 점수 (학생 × 대단원)';

-- ---------------------------------------------------------------------
-- 성취도평가·특이사항: 학생 × 과목 × 학년 (엑셀 성적표 시트 하나 = 학년)
-- ---------------------------------------------------------------------
CREATE TABLE student_course_note (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    subject_id          uuid NOT NULL,
    grade               text NOT NULL,
    achievement         text CHECK (achievement IN ('A','B','C','D','E')),
    note                text,
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, student_id, subject_id, grade),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, subject_id) REFERENCES subject(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE student_course_note IS '학년별 성취도평가와 특이사항 (학생 × 과목 × 학년)';

-- RLS: 학원 테이블
ALTER TABLE curriculum_lesson ENABLE ROW LEVEL SECURITY;
ALTER TABLE curriculum_lesson FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON curriculum_lesson
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE student_lesson_progress ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_lesson_progress FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_lesson_progress
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE student_unit_score ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_unit_score FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_unit_score
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE student_course_note ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_course_note FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_course_note
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
