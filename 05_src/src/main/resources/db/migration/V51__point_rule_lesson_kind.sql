-- =====================================================================
-- V51: 이벤트관리 출결 포인트를 본수업·클리닉 따로
--  - point_rule.lesson_kind : 수업 출결 기준(출석·지각·조퇴·결석·공결)이 어느 수업에 붙는지. LESSON 본수업(반 수업 포함) / CLINIC 클리닉
--    등원(CHECKIN)·과제·특별 기준은 NULL
--  - 기존 이벤트: 수업 출결 기준은 본수업 기준이 되고, 같은 점수의 클리닉 기준을 하나씩 더 넣는다 (지금까지와 합계가 같다)
-- =====================================================================
ALTER TABLE point_rule ADD COLUMN lesson_kind text CHECK (lesson_kind IN ('LESSON','CLINIC'));
COMMENT ON COLUMN point_rule.lesson_kind IS '수업 출결 기준의 수업 종류: LESSON 본수업 / CLINIC 클리닉. 등원·과제·특별은 NULL';

-- 같은 출결 상태를 본수업·클리닉에 하나씩 둘 수 있게, 클리닉 기준을 넣기 전에 바꾼다
DROP INDEX ux_point_rule_code;
CREATE UNIQUE INDEX ux_point_rule_code ON point_rule (event_id, kind, code, coalesce(lesson_kind, '')) WHERE code IS NOT NULL;

ALTER TABLE point_event NO FORCE ROW LEVEL SECURITY;
ALTER TABLE point_rule NO FORCE ROW LEVEL SECURITY;
UPDATE point_rule SET lesson_kind = 'LESSON',
       label = CASE WHEN label LIKE '본수업%' THEN label ELSE left('본수업 ' || label, 50) END
 WHERE kind = 'ATTENDANCE' AND code <> 'CHECKIN';
INSERT INTO point_rule (tenant_id, event_id, kind, code, lesson_kind, label, points, sort_order)
SELECT tenant_id, event_id, kind, code, 'CLINIC', left('클리닉 ' || regexp_replace(label, '^본수업\s*', ''), 50), points, sort_order + 100
  FROM point_rule WHERE kind = 'ATTENDANCE' AND lesson_kind = 'LESSON';
ALTER TABLE point_event FORCE ROW LEVEL SECURITY;
ALTER TABLE point_rule FORCE ROW LEVEL SECURITY;

ALTER TABLE point_rule ADD CONSTRAINT ck_point_rule_lesson_kind
    CHECK ((kind = 'ATTENDANCE' AND code <> 'CHECKIN') = (lesson_kind IS NOT NULL));
