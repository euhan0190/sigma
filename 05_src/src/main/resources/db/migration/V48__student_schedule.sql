-- =====================================================================
-- V48: 수업 관리 > 수업시간관리 (학생 개인별 주간 수업시간)
--  - student_schedule : 반 없이 학생에게 바로 지정하는 요일·시간. 유효기간(valid_from~valid_to)으로 변경 이력을 남긴다
--  - lesson.class_group_id 를 NULL 허용: NULL 이면 '개인 수업 회차' — 같은 날 같은 시각에 수업하는 학생들을 한 회차로 묶는다
--    (회차의 학생은 그 시각에 유효한 student_schedule 로 정해진다. 출결은 회차 단위 그대로)
--  - lesson_roster 뷰 : 회차별 대상 학생 (반 수강생 + 개인 수업시간 학생)
-- =====================================================================

CREATE TABLE student_schedule (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    day_of_week     smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),   -- ISO: 1=월 ~ 7=일
    start_time      time NOT NULL,
    end_time        time NOT NULL,
    valid_from      date NOT NULL,
    valid_to        date,                                                     -- NULL = 계속
    memo            text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (end_time > start_time),
    CHECK (valid_to IS NULL OR valid_to >= valid_from),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, created_by) REFERENCES tenant_member(tenant_id, id),
    -- 같은 학생·같은 요일·같은 시작 시각이 기간이 겹치게 두 번 들어가지 않도록
    CONSTRAINT ex_student_schedule_period EXCLUDE USING gist (
        student_id WITH =,
        day_of_week WITH =,
        start_time WITH =,
        daterange(valid_from, valid_to, '[]') WITH &&
    )
);
CREATE INDEX ix_student_schedule_student ON student_schedule (tenant_id, student_id, valid_from);
COMMENT ON TABLE student_schedule IS '학생 개인 주간 수업시간 (반 없이 지정). 변경은 기존 행의 valid_to 를 닫고 새 행을 추가한다';

ALTER TABLE student_schedule ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_schedule FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_schedule
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 개인 수업 회차: class_group_id 없음
ALTER TABLE lesson ALTER COLUMN class_group_id DROP NOT NULL;
COMMENT ON COLUMN lesson.class_group_id IS 'NULL = 개인 수업 회차 (같은 시각의 학생 개인 수업시간을 묶은 회차)';
CREATE UNIQUE INDEX ux_lesson_personal_slot ON lesson (tenant_id, starts_at, ends_at)
    WHERE type = 'REGULAR' AND class_group_id IS NULL;

-- 회차별 대상 학생. security_invoker 로 호출한 사용자의 RLS 가 그대로 적용된다
CREATE VIEW lesson_roster WITH (security_invoker = true) AS
SELECT l.id AS lesson_id, l.tenant_id, e.student_id
  FROM lesson l
  JOIN enrollment e ON e.class_group_id = l.class_group_id
                   AND e.start_date <= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date
                   AND (e.end_date IS NULL OR e.end_date >= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date)
 WHERE l.class_group_id IS NOT NULL
UNION
SELECT l.id, l.tenant_id, ss.student_id
  FROM lesson l
  JOIN student_schedule ss ON ss.tenant_id = l.tenant_id
                          AND ss.day_of_week = extract(isodow FROM (l.starts_at AT TIME ZONE 'Asia/Seoul'))
                          AND ss.start_time = (l.starts_at AT TIME ZONE 'Asia/Seoul')::time
                          AND ss.end_time = (l.ends_at AT TIME ZONE 'Asia/Seoul')::time
                          AND ss.valid_from <= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date
                          AND (ss.valid_to IS NULL OR ss.valid_to >= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date)
 WHERE l.class_group_id IS NULL;
COMMENT ON VIEW lesson_roster IS '회차별 대상 학생: 반 회차는 그날 수강 중인 학생, 개인 수업 회차는 그 시각이 유효한 개인 수업시간이 있는 학생 (학생 상태는 따지지 않음)';
