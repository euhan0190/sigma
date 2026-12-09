-- =====================================================================
-- 휴대폰 문자 발송: 학원 휴대폰에 설치한 Sigma 문자 앱이 문자(SMS·LMS)를 대신 보낸다 (휴대폰 요금제 사용, 메시지 포인트 차감 없음)
-- =====================================================================

-- 학원별 문자 발송 방식·하루 한도·기기 연결 키 (연결 키는 1회용, 해시만 저장)
CREATE TABLE tenant_sms_device_setting (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    sms_route           text NOT NULL DEFAULT 'VENDOR' CHECK (sms_route IN ('VENDOR','DEVICE')),   -- VENDOR = 문자 대행사(솔라피 등), DEVICE = 학원 휴대폰 앱
    daily_limit         int NOT NULL DEFAULT 400 CHECK (daily_limit BETWEEN 1 AND 2000),
    pairing_key_hash    text UNIQUE,
    pairing_expires_at  timestamptz,
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_sms_device_setting IS '문자 발송 방식(대행사/휴대폰)·하루 한도·1회용 기기 연결 키(SHA-256)';

ALTER TABLE tenant_sms_device_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_sms_device_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_sms_device_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 연결된 휴대폰 (기기 토큰은 해시만 저장)
CREATE TABLE sms_device (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    name            text NOT NULL,
    model           text,
    app_version     text,
    token_hash      text NOT NULL UNIQUE,
    enabled         boolean NOT NULL DEFAULT true,
    battery         int,
    charging        boolean,
    last_seen_at    timestamptz,
    last_error      text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);
CREATE INDEX ix_sms_device_tenant ON sms_device (tenant_id);
COMMENT ON TABLE sms_device IS '문자 발송용으로 연결한 학원 휴대폰 (Sigma 문자 앱)';

ALTER TABLE sms_device ENABLE ROW LEVEL SECURITY;
ALTER TABLE sms_device FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON sms_device
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 발송 경로: VENDOR = 문자 대행사(포인트 차감), DEVICE = 학원 휴대폰
ALTER TABLE message_send
    ADD COLUMN route text NOT NULL DEFAULT 'VENDOR' CHECK (route IN ('VENDOR','DEVICE'));

-- 휴대폰이 가져간 수신자 (결과 보고가 없으면 일정 시간 뒤 다시 가져갈 수 있다)
ALTER TABLE message_recipient
    ADD COLUMN device_id   uuid,
    ADD COLUMN claimed_at  timestamptz,
    ADD CONSTRAINT fk_message_recipient_device FOREIGN KEY (tenant_id, device_id) REFERENCES sms_device(tenant_id, id) ON DELETE SET NULL (device_id);
CREATE INDEX ix_message_recipient_device_sent ON message_recipient (device_id, sent_at) WHERE device_id IS NOT NULL;
