-- =====================================================================
-- 11: '미배정' 반 해체 (2026-12-05, 시그마수학 학원)
--
-- 배경: 수업이 반 단위가 아니라 학생 개인별로 정해져 있어, 등원 출결을 받으려고 모든 학생을 '미배정' 반(매일 17-19시)에
--       넣어 쓰고 있었다. V48(수업시간관리, student_schedule)로 학생 개인 수업시간을 지정할 수 있게 되어 반을 없앤다.
--
-- 처리:
--   1. 출결이 있는 '미배정' 회차는 개인 수업 회차(class_group_id NULL)로 바꿔 출결 기록을 그대로 남긴다
--   2. 출결이 없는 회차, 반 배정(enrollment), 반 시간표(class_schedule), 반, 반의 과정(course)을 지운다
--   수강료·청구·공지·과제·시험·할인이 이 반을 가리키면 중단한다 (2026-12-05 조사 시 모두 0건)
--
-- 실행 (V48 배포 후, 백업 먼저):
--   sudo -u postgres /usr/pgsql-18/bin/pg_dump -Fc sigmadb -f /var/backups/sigma/sigmadb-before-dissolve-$(date +%Y%m%d%H%M).dump
--   sudo -u postgres /usr/pgsql-18/bin/psql -d sigmadb -v ON_ERROR_STOP=1 -f 11_dissolve_unassigned_class.sql
-- postgres(슈퍼유저)로 실행하므로 RLS 의 영향을 받지 않는다.
-- =====================================================================
\set ON_ERROR_STOP on
BEGIN;

CREATE TEMP TABLE target ON COMMIT DROP AS
SELECT cg.id, cg.tenant_id, cg.course_id
  FROM class_group cg JOIN tenant t ON t.id = cg.tenant_id
 WHERE t.name = '시그마수학' AND cg.name = '미배정';

DO $$
DECLARE n int; refs int;
BEGIN
  SELECT count(*) INTO n FROM target;
  IF n <> 1 THEN RAISE EXCEPTION '미배정 반이 % 개입니다 (1개여야 함)', n; END IF;
  SELECT (SELECT count(*) FROM student_tuition s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM invoice_item s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM student_discount s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM notice_target s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM assignment s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM exam s JOIN target x ON s.class_group_id = x.id)
       + (SELECT count(*) FROM class_group c JOIN target x ON c.course_id = x.course_id AND c.id <> x.id)
    INTO refs;
  IF refs <> 0 THEN RAISE EXCEPTION '미배정 반을 가리키는 수강료·청구·공지 등이 % 건 있어 중단합니다', refs; END IF;
END $$;

-- 1. 출결이 있는 회차 → 개인 수업 회차
UPDATE lesson l SET class_group_id = NULL, teacher_member_id = NULL, updated_at = now()
  FROM target x
 WHERE l.class_group_id = x.id
   AND EXISTS (SELECT 1 FROM attendance a WHERE a.lesson_id = l.id);

-- 2. 나머지 정리
DELETE FROM lesson l USING target x WHERE l.class_group_id = x.id;
DELETE FROM enrollment e USING target x WHERE e.class_group_id = x.id;
DELETE FROM class_schedule s USING target x WHERE s.class_group_id = x.id;
DELETE FROM class_group c USING target x WHERE c.id = x.id;
DELETE FROM course c USING target x WHERE c.id = x.course_id;

SELECT (SELECT count(*) FROM class_group c JOIN tenant t ON t.id = c.tenant_id WHERE t.name = '시그마수학') AS classes_left,
       (SELECT count(*) FROM lesson l JOIN tenant t ON t.id = l.tenant_id WHERE t.name = '시그마수학' AND l.class_group_id IS NULL) AS personal_lessons,
       (SELECT count(*) FROM attendance a JOIN lesson l ON l.id = a.lesson_id JOIN tenant t ON t.id = l.tenant_id
         WHERE t.name = '시그마수학' AND l.class_group_id IS NULL) AS attendance_kept;

COMMIT;
