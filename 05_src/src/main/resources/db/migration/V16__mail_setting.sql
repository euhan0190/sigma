-- =====================================================================
-- V16: 메일 발송 설정 (운영 콘솔 > 연동 설정 > 메일 발송)
--  - mail_setting        : 플랫폼 공용 발신 계정. 가입 인증번호 메일이 여기로 나간다. 한 줄만 둔다
--  - tenant_mail_setting : 학원별 발신 계정. 꺼져 있거나 없으면 공용 계정으로 보낸다
--
-- Gmail을 쓸 때는 계정의 2단계 인증을 켜고 '앱 비밀번호'(16자)를 발급해 넣는다.
-- 일반 로그인 비밀번호로는 SMTP 인증이 되지 않는다.
-- 비밀번호는 PiiCipher로 암호화해 보관하고 화면에는 끝 4자리만 보여준다 (다른 비밀 값과 같은 규칙).
-- =====================================================================

CREATE TABLE mail_setting (
    id                      smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    enabled                 boolean NOT NULL DEFAULT false,
    host                    text NOT NULL DEFAULT 'smtp.gmail.com',
    port                    integer NOT NULL DEFAULT 587 CHECK (port BETWEEN 1 AND 65535),
    username                text NOT NULL DEFAULT '',   -- SMTP 로그인 계정 = 발신 주소 (Gmail 주소)
    password_enc            bytea,                      -- Google 앱 비밀번호
    password_last4          text,
    password_updated_at     timestamptz,
    from_name               text NOT NULL DEFAULT 'Sigma 학원관리',
    last_tested_at          timestamptz,
    last_test_ok            boolean,
    last_test_message       text,
    updated_by              uuid REFERENCES user_account(id),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
INSERT INTO mail_setting (id) VALUES (1);
REVOKE ALL ON mail_setting FROM sigma_app;
COMMENT ON TABLE mail_setting IS '플랫폼 공용 메일(SMTP) 발신 설정 — 가입 인증번호 메일 (한 줄)';

-- 학원별 발신 계정 (테넌트 데이터 → RLS)
CREATE TABLE tenant_mail_setting (
    tenant_id               uuid PRIMARY KEY REFERENCES tenant(id),
    enabled                 boolean NOT NULL DEFAULT false,
    host                    text NOT NULL DEFAULT 'smtp.gmail.com',
    port                    integer NOT NULL DEFAULT 587 CHECK (port BETWEEN 1 AND 65535),
    username                text NOT NULL DEFAULT '',
    password_enc            bytea,
    password_last4          text,
    password_updated_at     timestamptz,
    from_name               text NOT NULL DEFAULT '',
    use_shared              boolean NOT NULL DEFAULT true,  -- 학원 계정이 없을 때 공용 계정으로 보낼지
    last_tested_at          timestamptz,
    last_test_ok            boolean,
    last_test_message       text,
    updated_by              uuid REFERENCES user_account(id),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_mail_setting IS '학원별 메일(SMTP) 발신 설정 — 없으면 공용 계정 사용';

ALTER TABLE tenant_mail_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_mail_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_mail_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
