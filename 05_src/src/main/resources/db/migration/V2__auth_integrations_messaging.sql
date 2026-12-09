-- =====================================================================
-- V2: 인증(가입 인증번호·리프레시 토큰·소셜 계정), 외부 연동 설정, 학원별 카카오톡 채널,
--     메시지 발송 큐 보강
-- 관련: FR-CM-001~003, FR-PA-026, FR-AC-070~072, NHN Cloud/솔라피 알림톡 연동
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 인증 (플랫폼 테이블: sigma_platform 롤만 접근)
-- ---------------------------------------------------------------------
CREATE TABLE verification_code (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    purpose         text NOT NULL CHECK (purpose IN ('SIGNUP','PASSWORD_RESET')),
    channel         text NOT NULL CHECK (channel IN ('EMAIL','SMS')),
    target_hash     text NOT NULL,                         -- 이메일·휴대폰의 HMAC
    code_hash       text NOT NULL,
    attempts        int NOT NULL DEFAULT 0,
    expires_at      timestamptz NOT NULL,
    consumed_at     timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_verification_target ON verification_code (target_hash, created_at DESC);
COMMENT ON TABLE verification_code IS '가입·비밀번호 재설정 인증번호 (FR-CM-001, 005). 코드는 해시만 저장';

CREATE TABLE refresh_token (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    user_id             uuid NOT NULL REFERENCES user_account(id),
    family_id           uuid NOT NULL,                     -- 같은 로그인에서 회전된 토큰 묶음
    token_hash          text NOT NULL UNIQUE,
    session_tenant_id   uuid REFERENCES tenant(id),        -- 학원 세션 (운영 콘솔 세션은 NULL)
    session_member_id   uuid,
    platform            boolean NOT NULL DEFAULT false,
    expires_at          timestamptz NOT NULL,
    revoked_at          timestamptz,
    replaced_by         uuid,
    ip_address          inet,
    user_agent          text,
    created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_refresh_token_family ON refresh_token (family_id);
CREATE INDEX ix_refresh_token_user ON refresh_token (user_id) WHERE revoked_at IS NULL;
COMMENT ON TABLE refresh_token IS 'Refresh 토큰 (14일, 사용 시 회전, 재사용 탐지 시 묶음 전체 폐기 — NFR-SEC-008)';

-- 소셜 계정: 한 사용자에 카카오·네이버·구글을 각각 연결 (FR-CM-003)
CREATE TABLE user_social_account (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    user_id             uuid NOT NULL REFERENCES user_account(id),
    provider            text NOT NULL CHECK (provider IN ('KAKAO','NAVER','GOOGLE')),
    provider_user_id    text NOT NULL,
    email               text,
    linked_at           timestamptz NOT NULL DEFAULT now(),
    UNIQUE (provider, provider_user_id),
    UNIQUE (user_id, provider)
);
INSERT INTO user_social_account (user_id, provider, provider_user_id)
SELECT id, 'KAKAO', kakao_id FROM user_account WHERE kakao_id IS NOT NULL;
ALTER TABLE user_account DROP CONSTRAINT IF EXISTS user_account_check;
ALTER TABLE user_account DROP COLUMN kakao_id;

-- ---------------------------------------------------------------------
-- 2. 외부 연동 설정 (FR-PA-026). 비밀 값은 AES-256-GCM 암호문 + 끝 4자리만 평문
-- ---------------------------------------------------------------------
CREATE TABLE social_login_setting (
    provider                text PRIMARY KEY CHECK (provider IN ('KAKAO','NAVER','GOOGLE')),
    enabled                 boolean NOT NULL DEFAULT false,
    client_id               text NOT NULL DEFAULT '',
    client_secret_enc       bytea,
    client_secret_last4     text,
    client_secret_updated_at timestamptz,
    last_tested_at          timestamptz,
    last_test_ok            boolean,
    last_test_message       text,
    updated_by              uuid REFERENCES user_account(id),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
INSERT INTO social_login_setting (provider) VALUES ('KAKAO'), ('NAVER'), ('GOOGLE');

CREATE TABLE messaging_setting (
    id                          smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    vendor                      text NOT NULL DEFAULT 'NHN_CLOUD' CHECK (vendor IN ('NHN_CLOUD','SOLAPI')),
    api_key                     text NOT NULL DEFAULT '',  -- NHN: 앱키 / 솔라피: API Key
    api_secret_enc              bytea,                     -- NHN: Secret Key / 솔라피: API Secret
    api_secret_last4            text,
    api_secret_updated_at       timestamptz,
    sms_sender_number           text NOT NULL DEFAULT '',  -- 대체 발송 발신번호 (사전 등록)
    shared_channel_id           text NOT NULL DEFAULT '',
    shared_sender_key_enc       bytea,                     -- NHN: senderKey / 솔라피: pfId
    shared_sender_key_last4     text,
    shared_sender_key_updated_at timestamptz,
    sms_fallback                boolean NOT NULL DEFAULT true,
    last_tested_at              timestamptz,
    last_test_ok                boolean,
    last_test_message           text,
    updated_by                  uuid REFERENCES user_account(id),
    updated_at                  timestamptz NOT NULL DEFAULT now()
);
INSERT INTO messaging_setting (id) VALUES (1);

-- 학원별 카카오톡 채널 (테넌트 데이터 → RLS)
CREATE TABLE tenant_messaging_channel (
    tenant_id               uuid PRIMARY KEY REFERENCES tenant(id),
    channel_id              text,
    sender_key_enc          bytea,
    sender_key_last4        text,
    sender_key_updated_at   timestamptz,
    status                  text NOT NULL DEFAULT 'NOT_REGISTERED' CHECK (status IN ('CONNECTED','PENDING','NOT_REGISTERED','ERROR')),
    use_shared_channel      boolean NOT NULL DEFAULT true,
    updated_by              uuid REFERENCES user_account(id),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE tenant_messaging_channel ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_messaging_channel FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_messaging_channel
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- ---------------------------------------------------------------------
-- 3. 메시지 발송 큐 보강
-- ---------------------------------------------------------------------
ALTER TABLE message_send
    ADD COLUMN title            text NOT NULL DEFAULT '',
    ADD COLUMN target_label     text NOT NULL DEFAULT '',
    ADD COLUMN vendor           text,
    ADD COLUMN vendor_request_id text,
    ADD COLUMN attempts         int NOT NULL DEFAULT 0,
    ADD COLUMN error_message    text,
    ADD COLUMN started_at       timestamptz,
    ADD COLUMN completed_at     timestamptz;
ALTER TABLE message_send DROP CONSTRAINT message_send_status_check;
ALTER TABLE message_send ADD CONSTRAINT message_send_status_check
    CHECK (status IN ('QUEUED','SENDING','DONE','PARTIAL','CANCELED','FAILED'));
CREATE INDEX ix_message_send_dispatch ON message_send (coalesce(scheduled_at, created_at)) WHERE status = 'QUEUED';

ALTER TABLE message_recipient
    ADD COLUMN phone_hash       text,
    ADD COLUMN template_params  jsonb,
    ADD COLUMN recipient_seq    int;
-- 검색용 (같은 번호 중복 제거, 이력 조회)
CREATE INDEX ix_message_recipient_phone ON message_recipient (tenant_id, phone_hash);

-- ---------------------------------------------------------------------
-- 4. 권한: 인증·연동 테이블은 앱 롤(sigma_app)이 읽을 수 없게 한다
-- ---------------------------------------------------------------------
REVOKE ALL ON verification_code, refresh_token, user_social_account, social_login_setting, messaging_setting FROM sigma_app;
