-- =====================================================================
-- 14: 2026-12-01 ~ 12-04 수업 출결을 등록된 수업시간 기준으로 다시 만든다 (시그마수학)
--
-- 배경: 미배정 반 해체 때 출결을 보존하려고 남긴 '본수업 17:00-19:00' 회차(옛 미배정 반)가, 수업시간을 2026-12-01 부터 등록한 뒤에도
--       12-01~12-04 출결체크에 실제 수업과 함께 보였다. 그 출결은 모두 등원 자동 기록('등하원 자동')이다.
-- 처리:
--   1. 그 기간 대상 학생이 없는 개인 회차(옛 미배정 회차)와 그 출결을 지운다
--   2. 같은 기간 등하원 기록(checkin_log)을 시각 순으로 다시 돌려, 실제 등원 처리와 같은 규칙으로 수업 출결을 만든다
--      - 등원: 그날 아직 끝나지 않은 내 수업에 출석 (시작 10분 지나면 지각). 이미 있으면 그대로
--      - 하원: 아직 시작하지 않은 수업의 자동 출석은 지우고, 진행 중 수업(끝나기 10분 전보다 이르면)은 조퇴
--   11-23 ~ 11-30 은 등록된 수업시간이 없던 기간이라 그대로 둔다.
-- 먼저 화면(API)에서 12-01~12-04 를 한 번 조회해 실제 회차를 만들어 둘 것. postgres 로 실행 (RLS 무시)
-- =====================================================================
\set ON_ERROR_STOP on
BEGIN;

CREATE TEMP TABLE tgt ON COMMIT DROP AS
SELECT id AS tenant_id FROM tenant WHERE name = '시그마수학';

-- 1. 옛 미배정 회차 정리
CREATE TEMP TABLE legacy ON COMMIT DROP AS
SELECT l.id FROM lesson l JOIN tgt ON tgt.tenant_id = l.tenant_id
 WHERE l.class_group_id IS NULL
   AND l.starts_at >= '2026-12-01 00:00+09' AND l.starts_at < '2026-12-05 00:00+09'
   AND NOT EXISTS (SELECT 1 FROM lesson_roster lr WHERE lr.lesson_id = l.id);
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM attendance a JOIN legacy x ON x.id = a.lesson_id WHERE a.memo IS DISTINCT FROM '등하원 자동') THEN
    RAISE EXCEPTION '수기로 입력한 출결이 있어 중단합니다';
  END IF;
END $$;
SELECT count(*) AS legacy_lessons, (SELECT count(*) FROM attendance a JOIN legacy x ON x.id = a.lesson_id) AS legacy_attendance FROM legacy;
DELETE FROM attendance a USING legacy x WHERE a.lesson_id = x.id;
DELETE FROM lesson l USING legacy x WHERE l.id = x.id;

-- 실제 회차에 이미 있는 자동 출결도 다시 만들기 위해 지운다 (수기 입력은 남김)
DELETE FROM attendance a USING lesson l, tgt
 WHERE a.lesson_id = l.id AND l.tenant_id = tgt.tenant_id AND a.memo = '등하원 자동'
   AND l.starts_at >= '2026-12-01 00:00+09' AND l.starts_at < '2026-12-05 00:00+09';

-- 2. 등하원 기록 다시 돌리기
DO $$
DECLARE c record; day_start timestamptz; day_end timestamptz;
BEGIN
  FOR c IN
    SELECT cl.* FROM checkin_log cl JOIN tgt ON tgt.tenant_id = cl.tenant_id
      JOIN student st ON st.id = cl.student_id AND st.status = 'ENROLLED'
     WHERE cl.checked_at >= '2026-12-01 00:00+09' AND cl.checked_at < '2026-12-05 00:00+09'
     ORDER BY cl.checked_at
  LOOP
    day_start := date_trunc('day', c.checked_at AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul';
    day_end := day_start + interval '1 day';
    IF c.direction = 'IN' THEN
      INSERT INTO attendance (tenant_id, lesson_id, student_id, status, memo, checked_by, checked_at, updated_at)
      SELECT l.tenant_id, l.id, c.student_id,
             CASE WHEN c.checked_at <= l.starts_at + interval '10 minutes' THEN 'PRESENT' ELSE 'LATE' END,
             '등하원 자동', c.checked_by, c.checked_at, c.checked_at
        FROM lesson l JOIN lesson_roster lr ON lr.lesson_id = l.id AND lr.student_id = c.student_id
       WHERE l.status <> 'CANCELED' AND l.starts_at >= day_start AND l.starts_at < day_end AND l.ends_at > c.checked_at
      ON CONFLICT (lesson_id, student_id) DO NOTHING;
    ELSE
      DELETE FROM attendance a USING lesson l
       WHERE a.lesson_id = l.id AND a.student_id = c.student_id AND a.memo = '등하원 자동'
         AND l.starts_at > c.checked_at AND l.starts_at < day_end;
      UPDATE attendance a SET status = 'EARLY_LEAVE', updated_at = c.checked_at
        FROM lesson l
       WHERE a.lesson_id = l.id AND a.student_id = c.student_id AND a.status IN ('PRESENT', 'LATE')
         AND a.memo = '등하원 자동'  -- 나중에 손으로 고친 출결은 건드리지 않는다
         AND l.starts_at <= c.checked_at AND l.ends_at > c.checked_at + interval '10 minutes';
    END IF;
  END LOOP;
END $$;

SELECT (l.starts_at AT TIME ZONE 'Asia/Seoul')::date AS day,
       count(*) AS attendance,
       count(*) FILTER (WHERE a.status = 'PRESENT') AS present,
       count(*) FILTER (WHERE a.status = 'LATE') AS late,
       count(*) FILTER (WHERE a.status = 'EARLY_LEAVE') AS early_leave
  FROM attendance a JOIN lesson l ON l.id = a.lesson_id JOIN tgt ON tgt.tenant_id = l.tenant_id
 WHERE l.starts_at >= '2026-12-01 00:00+09' AND l.starts_at < '2026-12-05 00:00+09'
 GROUP BY 1 ORDER BY 1;

COMMIT;
