-- =====================================================================
-- V4: 학생별 수강료 (FR-AC-060 개정)
-- 수강료의 기준을 반(class_group)에서 학생(student_tuition)으로 옮긴다.
--  - class_group.tuition_amount는 반 배정 시 미리 채워 주는 '기본 수강료'로만 쓴다.
--  - 월 일괄 청구는 청구 월에 유효한 student_tuition 항목을 합산한 뒤 할인 정책을 적용한다.
--  - 청구서 항목(invoice_item)은 어느 학생 수강료에서 나왔는지 student_tuition_id로 남긴다.
-- =====================================================================

CREATE TABLE student_tuition (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    class_group_id      uuid,                              -- NULL = 반과 무관한 항목 (특강·교재비 등)
    enrollment_id       uuid,                              -- 반 배정으로 생긴 항목이면 그 배정
    name                text NOT NULL,                     -- 청구서에 찍히는 항목명
    billing_type        text NOT NULL DEFAULT 'MONTHLY' CHECK (billing_type IN ('MONTHLY','SESSION','PERIOD')),  -- CL-005
    amount              bigint NOT NULL CHECK (amount >= 0),                                                       -- 월 수강료
    discount_amount     bigint NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),                                   -- 학생 개별(임의) 할인
    discount_reason     text,
    start_month         date NOT NULL,                     -- 청구 시작 월(1일)
    end_month           date,                              -- 청구 마지막 월(1일). NULL = 계속 청구
    memo                text,
    created_by          uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (discount_amount <= amount),
    CHECK (extract(day FROM start_month) = 1),
    CHECK (end_month IS NULL OR (extract(day FROM end_month) = 1 AND end_month >= start_month)),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id),
    FOREIGN KEY (tenant_id, enrollment_id) REFERENCES enrollment(tenant_id, id),
    -- 같은 학생이 같은 반 수강료를 기간이 겹치게 두 번 청구받지 않도록
    CONSTRAINT ex_student_tuition_class_period EXCLUDE USING gist (
        student_id WITH =,
        class_group_id WITH =,
        daterange(start_month, end_month, '[]') WITH &&
    ) WHERE (class_group_id IS NOT NULL)
);
CREATE INDEX ix_student_tuition_student ON student_tuition (tenant_id, student_id);
CREATE INDEX ix_student_tuition_active ON student_tuition (tenant_id, start_month) WHERE end_month IS NULL;
COMMENT ON TABLE student_tuition IS '학생별 수강료 (FR-AC-060). 월 일괄 청구의 금액 기준';
COMMENT ON COLUMN class_group.tuition_amount IS '반 기본 수강료. 반 배정 시 student_tuition.amount의 초깃값으로만 쓴다';

ALTER TABLE student_tuition ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_tuition FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_tuition
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 청구서 항목 ↔ 학생 수강료 연결 (청구 금액은 여전히 invoice_item에 스냅샷으로 남는다)
ALTER TABLE invoice_item ADD COLUMN student_tuition_id uuid;
ALTER TABLE invoice_item
    ADD CONSTRAINT fk_invoice_item_student_tuition
    FOREIGN KEY (tenant_id, student_tuition_id) REFERENCES student_tuition(tenant_id, id);

-- 기존 데이터 이전: 수강 중인 반 배정마다 반 기본 수강료로 학생 수강료를 만든다
-- (끝난 배정은 이미 청구서 스냅샷에 금액이 남아 있으므로 옮기지 않는다)
INSERT INTO student_tuition (tenant_id, student_id, class_group_id, enrollment_id, name, billing_type, amount, start_month)
SELECT e.tenant_id, e.student_id, e.class_group_id, e.id,
       cg.name || ' 수강료', cg.billing_type, cg.tuition_amount,
       date_trunc('month', e.start_date)::date
  FROM enrollment e
  JOIN class_group cg ON cg.tenant_id = e.tenant_id AND cg.id = e.class_group_id
 WHERE e.end_date IS NULL;
