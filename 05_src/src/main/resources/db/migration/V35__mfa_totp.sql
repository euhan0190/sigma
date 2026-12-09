-- 2단계 인증(OTP, FR-CM-004). mfa_enabled·mfa_secret_enc는 V1에 있다.
-- mfa_last_step: 마지막으로 받아들인 TOTP 시간 구간(30초). 같은 코드를 두 번 쓰지 못하게 한다.
-- mfa_enabled_at: 설정한 시각 (운영 콘솔·내 정보 표시용)
-- mfa_failed_count: OTP 연속 실패 횟수. 5회면 계정을 15분 잠근다 (비밀번호 실패 횟수와 따로 센다)
ALTER TABLE user_account
    ADD COLUMN mfa_last_step    bigint,
    ADD COLUMN mfa_enabled_at   timestamptz,
    ADD COLUMN mfa_failed_count integer NOT NULL DEFAULT 0;
