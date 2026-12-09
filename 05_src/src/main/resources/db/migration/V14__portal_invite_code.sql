-- =====================================================================
-- V14: 학부모 포털 초대 코드
--  - 초대 링크(긴 토큰)와 함께 보호자가 직접 입력할 수 있는 짧은 초대 코드(8자, 예: K7QM-3XPA)를 발급한다
--  - 로그인 화면의 '학부모 가입'에서 코드를 입력해 가입한다. 토큰과 마찬가지로 해시만 저장한다
--  - 유효기간(72시간)·1회 사용·휴대폰 뒤 4자리 확인은 링크와 같다
-- =====================================================================

ALTER TABLE invitation ADD COLUMN code_hash text;
CREATE UNIQUE INDEX ux_invitation_code_hash ON invitation (code_hash) WHERE code_hash IS NOT NULL;
COMMENT ON COLUMN invitation.code_hash IS '보호자가 직접 입력하는 짧은 초대 코드의 해시 (학부모 포털)';
