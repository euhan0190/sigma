-- 현금영수증 발행 여부 (월별 수납에서 체크, 수납 내역·집계에 표시)
ALTER TABLE tuition_payment ADD COLUMN cash_receipt boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN tuition_payment.cash_receipt IS '현금영수증 발행 여부 (오프라인 수납에서 직원이 체크)';
