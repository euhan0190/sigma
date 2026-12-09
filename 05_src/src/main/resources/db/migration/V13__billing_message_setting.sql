-- =====================================================================
-- V13: 수납 알림 메시지 설정 (학원 설정 > 수납 알림)
--  - 청구서 발송(INVOICE_SEND)·미납 안내(INVOICE_REMIND)마다 발송 방법(문자/카카오 알림톡)과 기본 문구를 정한다
--  - 문자 문구와 알림톡 문구(카카오 승인 본문)·템플릿 코드를 따로 둔다. 발송 방법을 바꿔도 다른 쪽 문구는 남는다
--  - 설정이 없으면 화면·서버의 기본 문구(문자)를 쓴다
-- =====================================================================

CREATE TABLE billing_message_setting (
    tenant_id               uuid NOT NULL REFERENCES tenant(id),
    kind                    text NOT NULL CHECK (kind IN ('INVOICE_SEND','INVOICE_REMIND')),
    channel                 text NOT NULL DEFAULT 'SMS' CHECK (channel IN ('SMS','ALIMTALK')),
    sms_content             text NOT NULL CHECK (char_length(sms_content) BETWEEN 1 AND 1000),
    alimtalk_template_code  text,
    alimtalk_content        text CHECK (alimtalk_content IS NULL OR char_length(alimtalk_content) BETWEEN 1 AND 1000),
    updated_by              uuid,
    updated_at              timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, kind),
    CHECK (channel <> 'ALIMTALK' OR (alimtalk_template_code IS NOT NULL AND alimtalk_content IS NOT NULL))
);
COMMENT ON TABLE billing_message_setting IS '수납 알림(청구서 발송·미납 안내) 발송 방법과 문구';

ALTER TABLE billing_message_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE billing_message_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON billing_message_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
