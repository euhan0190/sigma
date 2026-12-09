-- =====================================================================
-- V6: 학생별 수강료 API 대비 구조 보완 (FR-AC-060)
--  - V4에서 만든 student_tuition에 updated_at 트리거가 빠져 있었다 (V1의 일괄 적용 이후에 생긴 테이블)
--  - 반 기본 수강료를 바꿀 때 같은 반 학생 수강료를 찾는 인덱스
--  - 학생 수강료 변경 이력: 금액·할인·기간을 누가 언제 바꿨는지 남긴다 (수강료 분쟁 대응)
-- =====================================================================

CREATE TRIGGER trg_student_tuition_updated_at BEFORE UPDATE ON student_tuition
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_student_tuition_class ON student_tuition (tenant_id, class_group_id) WHERE class_group_id IS NOT NULL;

ALTER TABLE student_tuition ADD COLUMN updated_by uuid;

CREATE TABLE student_tuition_history (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_tuition_id  uuid NOT NULL,
    student_id          uuid NOT NULL,
    name                text NOT NULL,
    action              text NOT NULL CHECK (action IN ('CREATE','UPDATE','END','DELETE')),
    amount              bigint NOT NULL,
    discount_amount     bigint NOT NULL,
    start_month         date NOT NULL,
    end_month           date,
    changed_by          uuid,
    changed_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    -- 삭제한 항목의 이력도 남겨야 하므로 student_tuition에는 FK를 걸지 않는다
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_student_tuition_history_student ON student_tuition_history (tenant_id, student_id, changed_at DESC);
COMMENT ON TABLE student_tuition_history IS '학생 수강료 변경 이력 (FR-AC-060)';

ALTER TABLE student_tuition_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_tuition_history FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_tuition_history
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
