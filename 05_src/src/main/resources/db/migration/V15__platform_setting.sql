-- 플랫폼 전체 환경설정 (운영 콘솔). 한 줄만 둔다
-- social_login_enabled: 간편 로그인 전체 사용 여부. 끄면 로그인 화면에 소셜 로그인 버튼을 보이지 않는다 (FR-CM-003, FR-PA-026)
CREATE TABLE platform_setting (
    id                      smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    social_login_enabled    boolean NOT NULL DEFAULT true,
    updated_by              uuid REFERENCES user_account(id),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
INSERT INTO platform_setting (id) VALUES (1);
REVOKE ALL ON platform_setting FROM sigma_app;
COMMENT ON TABLE platform_setting IS '플랫폼 전체 환경설정 (운영 콘솔, 한 줄)';
