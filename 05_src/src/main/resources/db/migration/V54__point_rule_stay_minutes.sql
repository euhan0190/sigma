-- =====================================================================
-- V54: 이벤트관리 출결 포인트 — 시간(분)
--  - code STAY_MINUTES : 그날 첫 등원 ~ 마지막 하원 사이의 분 × points(1분당 포인트), max_points 를 넘지 않는다.
--    등원·하원 중 하나만 있으면 min_points. 하루 1번
--  - point_rule.min_points / max_points : STAY_MINUTES 기준에만 쓴다 (필수)
-- =====================================================================
ALTER TABLE point_rule DROP CONSTRAINT ck_point_rule_attendance_code;
ALTER TABLE point_rule ADD CONSTRAINT ck_point_rule_attendance_code
    CHECK (kind <> 'ATTENDANCE' OR code IN ('CHECKIN','STAY_MINUTES','PRESENT','LATE','EARLY_LEAVE','ABSENT','EXCUSED'));

ALTER TABLE point_rule DROP CONSTRAINT ck_point_rule_lesson_kind;
ALTER TABLE point_rule ADD CONSTRAINT ck_point_rule_lesson_kind
    CHECK ((kind = 'ATTENDANCE' AND code NOT IN ('CHECKIN','STAY_MINUTES')) = (lesson_kind IS NOT NULL));

ALTER TABLE point_rule ADD COLUMN min_points int CHECK (min_points BETWEEN 0 AND 100000);
ALTER TABLE point_rule ADD COLUMN max_points int CHECK (max_points BETWEEN 0 AND 100000);
ALTER TABLE point_rule ADD CONSTRAINT ck_point_rule_stay_minutes
    CHECK (CASE WHEN code = 'STAY_MINUTES'
                THEN min_points IS NOT NULL AND max_points IS NOT NULL AND max_points >= min_points
                ELSE min_points IS NULL AND max_points IS NULL END);
COMMENT ON COLUMN point_rule.min_points IS '시간(분) 기준: 등원·하원 중 하나만 있는 날의 포인트';
COMMENT ON COLUMN point_rule.max_points IS '시간(분) 기준: 하루 최대 포인트 (분 × 1분당 포인트가 넘지 않게)';
