-- =====================================================================
-- 현금영수증 발급 (토스페이먼츠 현금영수증 API)
--  - 학원별 토스페이먼츠 시크릿 키 (test_sk_… = 테스트, live_sk_… = 운영). PiiCipher 로 암호화
--  - 발급·취소 이력. 현장 수납(현금·계좌이체) 한 건에 발급하거나, 수납과 무관하게 따로 발급할 수 있다
-- =====================================================================

CREATE TABLE tenant_cash_receipt_setting (
    tenant_id           uuid PRIMARY KEY REFERENCES tenant(id),
    enabled             boolean NOT NULL DEFAULT false,
    provider            text NOT NULL DEFAULT 'TOSS' CHECK (provider IN ('TOSS')),
    secret_key_enc      bytea,
    secret_key_last4    text,
    secret_key_test     boolean,                           -- test_sk_ 로 시작하면 테스트 환경
    secret_key_updated_at timestamptz,
    default_type        text NOT NULL DEFAULT '소득공제' CHECK (default_type IN ('소득공제','지출증빙')),
    last_tested_at      timestamptz,
    last_test_ok        boolean,
    last_test_message   text,
    updated_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE tenant_cash_receipt_setting IS '학원별 현금영수증 발급 대행(토스페이먼츠) 시크릿 키(PiiCipher 암호화)';

ALTER TABLE tenant_cash_receipt_setting ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_cash_receipt_setting FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_cash_receipt_setting
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

CREATE TABLE cash_receipt (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    payment_id          uuid,                              -- 현장 수납 건 (없으면 따로 발급)
    order_id            text NOT NULL,                     -- 토스 orderId (영문·숫자·-_= 6~64자)
    order_name          text NOT NULL,
    receipt_type        text NOT NULL CHECK (receipt_type IN ('소득공제','지출증빙')),
    identity_enc        bytea NOT NULL,                    -- 휴대폰·현금영수증카드·사업자번호 (암호화)
    identity_masked     text NOT NULL,
    amount              bigint NOT NULL CHECK (amount > 0),
    canceled_amount     bigint NOT NULL DEFAULT 0,
    test_mode           boolean NOT NULL,
    status              text NOT NULL CHECK (status IN ('REQUESTED','ISSUED','FAILED','CANCELED','PARTIAL_CANCELED')),
    issue_status        text,                              -- 토스 issueStatus: IN_PROGRESS / COMPLETED / FAILED
    receipt_key         text,
    issue_number        text,                              -- 현금영수증 발급번호
    receipt_url         text,
    cancel_receipt_key  text,
    failure_code        text,
    failure_message     text,
    requested_at        timestamptz NOT NULL DEFAULT now(),
    canceled_at         timestamptz,
    created_by          uuid,
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, order_id),
    FOREIGN KEY (tenant_id, payment_id) REFERENCES tuition_payment(tenant_id, id)
);
CREATE INDEX ix_cash_receipt_month ON cash_receipt (tenant_id, requested_at);
CREATE INDEX ix_cash_receipt_payment ON cash_receipt (tenant_id, payment_id) WHERE payment_id IS NOT NULL;
COMMENT ON TABLE cash_receipt IS '현금영수증 발급·취소 이력 (토스페이먼츠). status 는 sigma 기준, issue_status 는 토스 응답 그대로';

ALTER TABLE cash_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE cash_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cash_receipt
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
