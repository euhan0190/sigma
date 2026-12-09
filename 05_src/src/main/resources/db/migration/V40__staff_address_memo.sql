-- =====================================================================
-- V40: 직원 등록 추가 항목 (강사·직원 > 직원 등록·정보 수정)
--  - 주소: 개인정보이므로 암호화해 저장 (PiiCipher)
--  - 비고: 학원 내부 메모
--  - 과목은 기존 tenant_member.subject (V10). 강사가 아닌 직원도 입력할 수 있다
-- =====================================================================

ALTER TABLE tenant_member
    ADD COLUMN address_enc bytea,
    ADD COLUMN memo        text CHECK (memo IS NULL OR char_length(memo) <= 1000);

COMMENT ON COLUMN tenant_member.address_enc IS '직원 주소 (암호화)';
COMMENT ON COLUMN tenant_member.memo IS '직원 비고 (학원 내부 메모)';
