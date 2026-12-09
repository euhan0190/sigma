-- =====================================================================
-- V5: 등하원(출결 등록 앱) 알림과 문자(SMS) 발송
--  - 학원별 등하원 알림 설정: 발송 방법(문자/카카오 알림톡/사용 안 함)과 문구 (FR-AC-041, 042, 102)
--  - 등하원 기록에 알림 결과 연결
--  - 자동 발송은 템플릿 없이 알림톡 템플릿 코드를 발송 요청에 직접 둔다
--  - NHN Cloud는 문자(SMS) 상품의 앱키·시크릿이 알림톡과 다르다
-- =====================================================================

CREATE TABLE checkin_notify_setting (
    tenant_id               uuid PRIMARY KEY REFERENCES tenant(id),
    channel                 text NOT NULL DEFAULT 'NONE' CHECK (channel IN ('NONE','SMS','ALIMTALK')),
    check_in_content        text NOT NULL DEFAULT '[#{학원명}] #{학생명} 학생이 #{시각}에 등원했습니다.',
    check_out_content       text NOT NULL DEFAULT '[#{학원명}] #{학생명} 학생이 #{시각}에 하원했습니다.',
    check_in_template_code  text,                          -- 알림톡: 카카오 승인 템플릿 코드
    check_out_template_code text,
    updated_by              uuid,
    updated_at              timestamptz NOT NULL DEFAULT now(),
    CHECK (char_length(check_in_content) BETWEEN 1 AND 1000),
    CHECK (char_length(check_out_content) BETWEEN 1 AND 1000)
);
COMMENT ON TABLE checkin_notify_setting IS '등하원 알림 설정 (학원 설정 > 등하원 알림)';
ALTER TABLE checkin_notify_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE checkin_notify_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON checkin_notify_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

ALTER TABLE checkin_log
    ADD COLUMN checked_by       uuid,
    ADD COLUMN notify_status    text NOT NULL DEFAULT 'OFF' CHECK (notify_status IN ('OFF','QUEUED','SKIPPED')),
    ADD COLUMN notify_message   text,                       -- 건너뛴 사유 등
    ADD COLUMN message_send_id  uuid,
    ADD CONSTRAINT fk_checkin_log_message_send FOREIGN KEY (tenant_id, message_send_id) REFERENCES message_send(tenant_id, id);

ALTER TABLE message_send ADD COLUMN alimtalk_template_code text;

ALTER TABLE messaging_setting
    ADD COLUMN sms_app_key              text NOT NULL DEFAULT '',  -- NHN Cloud SMS 앱키 (솔라피는 API Key를 같이 쓴다)
    ADD COLUMN sms_secret_enc           bytea,
    ADD COLUMN sms_secret_last4         text,
    ADD COLUMN sms_secret_updated_at    timestamptz;
