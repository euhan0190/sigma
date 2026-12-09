-- =====================================================================
-- 15: 등록된 수업시간(2026-12-01~) 이전의 옛 '미배정' 회차 정리 (시그마수학)
--
-- 미배정 반 해체(11) 때 출결을 남기려고 개인 회차로 바꾼 2026-11-23~11-30 의 '본수업 17:00-19:00' 회차는 실제 수업이 아니라
-- 출결현황(학생)·출결체크에 실제와 다른 수업·출결로 보였다. 그 출결은 모두 등원 자동 기록이고, 근거인 등하원 기록(checkin_log)은 그대로
-- 남으므로 회차와 자동 출결만 지운다 (출결현황(학생)에는 그날 등하원 시각이 계속 보인다).
-- =====================================================================
\set ON_ERROR_STOP on
BEGIN;
CREATE TEMP TABLE legacy ON COMMIT DROP AS
SELECT l.id FROM lesson l JOIN tenant t ON t.id = l.tenant_id
 WHERE t.name = '시그마수학' AND l.class_group_id IS NULL AND l.starts_at < '2026-12-01 00:00+09'
   AND NOT EXISTS (SELECT 1 FROM lesson_roster lr WHERE lr.lesson_id = l.id);
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM attendance a JOIN legacy x ON x.id = a.lesson_id WHERE a.memo IS DISTINCT FROM '등하원 자동')
     OR EXISTS (SELECT 1 FROM study_log s JOIN legacy x ON x.id = s.class_lesson_id)
     OR EXISTS (SELECT 1 FROM lesson m JOIN legacy x ON x.id = m.original_lesson_id) THEN
    RAISE EXCEPTION '수기 출결·학습 기록·보강이 걸린 회차가 있어 중단합니다';
  END IF;
END $$;
SELECT count(*) AS lessons, (SELECT count(*) FROM attendance a JOIN legacy x ON x.id = a.lesson_id) AS attendance FROM legacy;
DELETE FROM attendance a USING legacy x WHERE a.lesson_id = x.id;
DELETE FROM lesson l USING legacy x WHERE l.id = x.id;
COMMIT;
