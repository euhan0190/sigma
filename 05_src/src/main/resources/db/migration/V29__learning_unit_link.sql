-- 과제·시험을 진도표 대단원에 연결 (학습 관리 > 과제·학습지, 평가·성적)
--   어느 단원 과제·시험인지 남겨 학생별 학습 현황에서 진도와 함께 볼 수 있게 한다. 연결은 선택
--   진도표 단원을 지우면 연결만 끊는다 (tenant_id는 그대로 두도록 unit_id만 NULL)
ALTER TABLE assignment ADD COLUMN unit_id uuid;
ALTER TABLE assignment
    ADD CONSTRAINT fk_assignment_unit FOREIGN KEY (tenant_id, unit_id)
        REFERENCES curriculum_unit(tenant_id, id) ON DELETE SET NULL (unit_id);
CREATE INDEX ix_assignment_unit ON assignment (tenant_id, unit_id) WHERE unit_id IS NOT NULL;
COMMENT ON COLUMN assignment.unit_id IS '진도표 대단원 (선택)';

ALTER TABLE exam ADD COLUMN unit_id uuid;
ALTER TABLE exam
    ADD CONSTRAINT fk_exam_unit FOREIGN KEY (tenant_id, unit_id)
        REFERENCES curriculum_unit(tenant_id, id) ON DELETE SET NULL (unit_id);
CREATE INDEX ix_exam_unit ON exam (tenant_id, unit_id) WHERE unit_id IS NOT NULL;
COMMENT ON COLUMN exam.unit_id IS '진도표 대단원 (선택)';
