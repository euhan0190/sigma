-- =====================================================================
-- V49: 수업시간관리 — 학생 개인 수업시간을 '수업(본수업)'과 '클리닉' 두 가지로
--  - student_schedule.kind : LESSON 본수업 / CLINIC 클리닉 (본수업 앞뒤에 붙는 개인 클리닉)
--  - lesson.personal_kind  : 개인 회차(class_group_id NULL)의 종류. 같은 시각이라도 본수업과 클리닉은 다른 회차
--  반 시간표(class_schedule)는 본수업만 다룬다. 클리닉은 수업시간관리에서 학생별로 지정한다.
-- =====================================================================

ALTER TABLE student_schedule
    ADD COLUMN kind text NOT NULL DEFAULT 'LESSON' CHECK (kind IN ('LESSON','CLINIC'));
COMMENT ON COLUMN student_schedule.kind IS 'LESSON 본수업 / CLINIC 클리닉';

ALTER TABLE lesson
    ADD COLUMN personal_kind text CHECK (personal_kind IN ('LESSON','CLINIC'));
COMMENT ON COLUMN lesson.personal_kind IS '개인 회차(class_group_id NULL)의 종류: LESSON 본수업 / CLINIC 클리닉. 반 회차는 NULL';

-- 기존 개인 회차는 본수업 (FORCE RLS 라 마이그레이션 사용자도 정책을 받으므로 잠시 끈다)
ALTER TABLE lesson NO FORCE ROW LEVEL SECURITY;
UPDATE lesson SET personal_kind = 'LESSON' WHERE class_group_id IS NULL AND personal_kind IS NULL;
ALTER TABLE lesson FORCE ROW LEVEL SECURITY;

DROP INDEX ux_lesson_personal_slot;
CREATE UNIQUE INDEX ux_lesson_personal_slot ON lesson (tenant_id, starts_at, ends_at, personal_kind)
    WHERE type = 'REGULAR' AND class_group_id IS NULL;

CREATE OR REPLACE VIEW lesson_roster WITH (security_invoker = true) AS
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
                          AND ss.kind = coalesce(l.personal_kind, 'LESSON')
                          AND ss.day_of_week = extract(isodow FROM (l.starts_at AT TIME ZONE 'Asia/Seoul'))
                          AND ss.start_time = (l.starts_at AT TIME ZONE 'Asia/Seoul')::time
                          AND ss.end_time = (l.ends_at AT TIME ZONE 'Asia/Seoul')::time
                          AND ss.valid_from <= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date
                          AND (ss.valid_to IS NULL OR ss.valid_to >= (l.starts_at AT TIME ZONE 'Asia/Seoul')::date)
 WHERE l.class_group_id IS NULL;
