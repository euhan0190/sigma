-- 과제를 학생별로 등록 (학습 관리 > 과제)
--   target CLASS    : 반 전체 — 등록할 때 그 반의 현재 수강생 모두에게 낸다
--   target STUDENTS : 학생 선택 — 고른 학생에게만 낸다. 반은 고르지 않아도 된다
-- 과제를 받은 학생은 assignment_submission 행으로 정해진다 (포털도 이 행으로 보여 준다)
ALTER TABLE assignment ALTER COLUMN class_group_id DROP NOT NULL;
ALTER TABLE assignment ADD COLUMN target text NOT NULL DEFAULT 'CLASS' CHECK (target IN ('CLASS','STUDENTS'));
CREATE INDEX ix_assignment_submission_student ON assignment_submission (tenant_id, student_id);
