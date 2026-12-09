-- =====================================================================
-- V45: 이벤트관리 출결 포인트에 '등원 (하루 1회)' 기준 추가
--  - CHECKIN: 출결 등록 앱(키패드)·수동으로 등원한 날마다 1회. 반 배정·수업이 없어도 이벤트 대상이면 쌓인다
--  - 그날 수업 출결 기록이 있고 그 상태의 기준이 이벤트에 있으면 수업 출결로 계산하고 등원 점수는 주지 않는다 (이중 적립 방지)
--  - 기존 이벤트에는 '출석' 기준과 같은 점수(없으면 10)로 등원 기준을 넣는다
-- =====================================================================
DO $$
DECLARE c text;
BEGIN
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'point_rule'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%EXCUSED%'
  LOOP
    EXECUTE format('ALTER TABLE point_rule DROP CONSTRAINT %I', c);
  END LOOP;
END $$;
ALTER TABLE point_rule ADD CONSTRAINT ck_point_rule_attendance_code
    CHECK (kind <> 'ATTENDANCE' OR code IN ('CHECKIN','PRESENT','LATE','EARLY_LEAVE','ABSENT','EXCUSED'));

-- FORCE RLS라 소유자 롤도 정책을 받는다: 백필하는 동안만 풀었다가 다시 건다
ALTER TABLE point_event NO FORCE ROW LEVEL SECURITY;
ALTER TABLE point_rule NO FORCE ROW LEVEL SECURITY;
INSERT INTO point_rule (tenant_id, event_id, kind, code, label, points, sort_order)
SELECT e.tenant_id, e.id, 'ATTENDANCE', 'CHECKIN', '등원',
       coalesce((SELECT r.points FROM point_rule r WHERE r.event_id = e.id AND r.code = 'PRESENT'), 10), -1
  FROM point_event e
 WHERE NOT EXISTS (SELECT 1 FROM point_rule r WHERE r.event_id = e.id AND r.code = 'CHECKIN');
ALTER TABLE point_event FORCE ROW LEVEL SECURITY;
ALTER TABLE point_rule FORCE ROW LEVEL SECURITY;
