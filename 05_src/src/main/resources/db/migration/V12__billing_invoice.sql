-- =====================================================================
-- V12: 청구·수납 실제 연결 (청구서, 월 일괄 청구, 미납, 수납 내역)
--  - 할인 정책 종류에 '2과목 이상 수강(MULTI_CLASS)'을 추가한다
--    (자동 할인: MULTI_CLASS = 두 번째 반 항목, LONG_TERM = 1년 이상 수강 시 첫 항목, SIBLING = 같은 보호자의 재원생이 있으면 첫 항목)
--  - 청구서 번호는 학원·청구월마다 순번 (예: 2026-11-0001, 유일 제약은 V1에 있음)
-- =====================================================================
ALTER TABLE discount_policy DROP CONSTRAINT discount_policy_kind_check;
ALTER TABLE discount_policy ADD CONSTRAINT discount_policy_kind_check
    CHECK (kind IN ('SIBLING','LONG_TERM','MULTI_CLASS','MANUAL'));

CREATE INDEX ix_tuition_payment_paid ON tuition_payment (tenant_id, paid_at DESC);
