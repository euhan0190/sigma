-- =====================================================================
-- 결제선생(페이민트) 모바일 청구서 연동: 학원별 API 설정, 청구서별 결제선생 발송 상태
-- =====================================================================

CREATE TABLE tenant_payssam_setting (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    enabled             boolean NOT NULL DEFAULT false,
    env                 text NOT NULL DEFAULT 'SANDBOX' CHECK (env IN ('SANDBOX','PROD')),
    base_url            text,                              -- 운영 API 주소 (연동 검수 후 결제선생이 제공)
    api_key_enc         bytea,
    api_key_last4       text,
    api_key_updated_at  timestamptz,
    member_code         text,                              -- 파트너 사용자 코드 (member)
    merchant_code       text,                              -- 파트너 매장 코드 (merchant)
    send_type           text NOT NULL DEFAULT 'TALK' CHECK (send_type IN ('TALK','URL')),
    bill_issuer         text,                              -- 청구서 발급처명 (없으면 결제선생 사업장명)
    expire_days         int NOT NULL DEFAULT 14 CHECK (expire_days BETWEEN 1 AND 90),
    last_tested_at      timestamptz,
    last_test_ok        boolean,
    last_test_message   text,
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_payssam_setting IS '학원별 결제선생 API 키(PiiCipher 암호화)·사업장 코드·발송 방식';

ALTER TABLE tenant_payssam_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_payssam_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_payssam_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 청구서 한 건에 결제선생 청구서는 하나만 살아 있다 (파기 후 다시 보내면 새 bill_id)
ALTER TABLE invoice
    ADD COLUMN payssam_bill_id  text,
    ADD COLUMN payssam_price    bigint,
    ADD COLUMN payssam_url      text,
    ADD COLUMN payssam_state    text CHECK (payssam_state IN ('W','F','C','D')),
    ADD COLUMN payssam_sent_at  timestamptz;
CREATE UNIQUE INDEX ux_invoice_payssam_bill ON invoice (tenant_id, payssam_bill_id) WHERE payssam_bill_id IS NOT NULL;
COMMENT ON COLUMN invoice.payssam_state IS '결제선생 청구서 상태: W 미결제, F 결제완료, C 결제취소, D 파기';
