-- =====================================================================
-- V55: 회계 관리 — 지출(경비)·증빙·고정자산 (종합소득세 신고 준비용 장부)
--  - expense          : 지출 한 건 = 간편장부 한 줄. 계정과목·결제수단·증빙 종류·사업 사용 비율
--  - expense_file     : 영수증·청첩장 캡처 등 증빙 파일 (5년 보관)
--  - fixed_asset      : 100만 원 초과 비품·인테리어·간판 등 감가상각 자산 (정액법)
--  - expense_merchant_rule : 카드 내역 가져오기 때 가맹점 → 계정과목 자동 분류 (사용자가 고친 것을 기억)
--  - accounting_setting    : 세법 기준값(3만 원·20만 원·100만 원·접대비 한도)과 마감한 연도
--  세무 신고 대리가 아니라 장부 정리 도구다. 기준값은 개정될 수 있어 설정으로 둔다.
-- =====================================================================

CREATE TABLE expense (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    spent_on        date NOT NULL,
    amount          bigint NOT NULL CHECK (amount > 0),
    merchant        text NOT NULL,
    account         text NOT NULL,
    pay_method      text NOT NULL CHECK (pay_method IN ('OWN_CARD','SPOUSE_CARD','TRANSFER','CASH','OTHER')),
    proof_type      text NOT NULL CHECK (proof_type IN ('CARD','CASH_RECEIPT','TAX_INVOICE','INVOICE','SIMPLE_RECEIPT','EVENT_NOTICE','OTHER_DOC','NONE')),
    business_ratio  int NOT NULL DEFAULT 100 CHECK (business_ratio BETWEEN 1 AND 100),
    counterparty    text,
    memo            text,
    spouse_excluded boolean NOT NULL DEFAULT false,
    source          text NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL','IMPORT')),
    import_key      text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);
CREATE INDEX ix_expense_date ON expense (tenant_id, spent_on);
CREATE UNIQUE INDEX ux_expense_import_key ON expense (tenant_id, import_key) WHERE import_key IS NOT NULL;
COMMENT ON TABLE expense IS '지출(경비) 장부. 종합소득세 필요경비 정리용';
COMMENT ON COLUMN expense.account IS '계정과목 코드 (RENT, SUPPLIES, ENTERTAINMENT, EVENT_GIFT …) — 코드 목록은 ExpenseController.ACCOUNTS';
COMMENT ON COLUMN expense.business_ratio IS '사업 사용 비율(%). 차량·휴대폰·자택처럼 개인 용도와 섞인 지출은 업무 사용분만 경비';
COMMENT ON COLUMN expense.counterparty IS '상대방·관계 (경조사비: 원생 ○○○ 학부모 등)';
COMMENT ON COLUMN expense.spouse_excluded IS '배우자 카드 결제분을 배우자 연말정산 카드 공제에서 뺐는지';
COMMENT ON COLUMN expense.import_key IS '카드 내역 가져오기 중복 방지 키 (날짜|금액|가맹점|순번)';

CREATE TABLE expense_file (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    expense_id      uuid NOT NULL,
    file_name       text NOT NULL,
    content_type    text NOT NULL,
    size_bytes      bigint NOT NULL,
    data            bytea NOT NULL,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, expense_id) REFERENCES expense(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_expense_file_expense ON expense_file (tenant_id, expense_id);
COMMENT ON TABLE expense_file IS '지출 증빙 파일 (영수증 사진, 청첩장·부고 캡처, 계약서)';

CREATE TABLE fixed_asset (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    name            text NOT NULL,
    category        text NOT NULL CHECK (category IN ('EQUIPMENT','INTERIOR','SIGN','VEHICLE','OTHER')),
    acquired_on     date NOT NULL,
    cost            bigint NOT NULL CHECK (cost > 0),
    useful_years    int NOT NULL DEFAULT 5 CHECK (useful_years BETWEEN 1 AND 40),
    proof_type      text NOT NULL DEFAULT 'TAX_INVOICE'
                    CHECK (proof_type IN ('CARD','CASH_RECEIPT','TAX_INVOICE','INVOICE','SIMPLE_RECEIPT','OTHER_DOC','NONE')),
    disposed_on     date,
    memo            text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (disposed_on IS NULL OR disposed_on >= acquired_on)
);
COMMENT ON TABLE fixed_asset IS '감가상각 자산 (정액법, 취득 월부터 월할). 폐기·철거하면 남은 금액을 그해 비용으로';

CREATE TABLE expense_merchant_rule (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    merchant_key    text NOT NULL,
    account         text NOT NULL,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, merchant_key)
);
COMMENT ON TABLE expense_merchant_rule IS '가맹점 → 계정과목 학습 (가져오기에서 고친 분류를 다음부터 그대로 적용)';

CREATE TABLE accounting_setting (
    tenant_id                uuid PRIMARY KEY REFERENCES tenant(id),
    proof_threshold          bigint NOT NULL DEFAULT 30000,
    event_gift_limit         bigint NOT NULL DEFAULT 200000,
    asset_threshold          bigint NOT NULL DEFAULT 1000000,
    entertainment_base       bigint NOT NULL DEFAULT 36000000,
    entertainment_rate_bp    int NOT NULL DEFAULT 30,
    closed_years             int[] NOT NULL DEFAULT '{}',
    updated_at               timestamptz NOT NULL DEFAULT now()
);
COMMENT ON COLUMN accounting_setting.proof_threshold IS '이 금액 초과 지출은 적격증빙 필요 (3만 원)';
COMMENT ON COLUMN accounting_setting.event_gift_limit IS '경조사비 청첩장·부고로 인정되는 건당 한도 (20만 원)';
COMMENT ON COLUMN accounting_setting.asset_threshold IS '이 금액 초과 비품은 감가상각 자산 (100만 원)';
COMMENT ON COLUMN accounting_setting.entertainment_base IS '접대비(기업업무추진비) 기본 한도 — 중소기업 연 3,600만 원 (영업 개월 수로 월할)';
COMMENT ON COLUMN accounting_setting.entertainment_rate_bp IS '수입금액 비례 한도 (1/10000). 30 = 0.3%';
COMMENT ON COLUMN accounting_setting.closed_years IS '신고를 마쳐 수정을 잠근 연도';

CREATE TRIGGER trg_expense_updated_at BEFORE UPDATE ON expense
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER trg_fixed_asset_updated_at BEFORE UPDATE ON fixed_asset
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER trg_accounting_setting_updated_at BEFORE UPDATE ON accounting_setting
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER trg_expense_merchant_rule_updated_at BEFORE UPDATE ON expense_merchant_rule
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['expense','expense_file','fixed_asset','expense_merchant_rule','accounting_setting'] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I
        USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
        WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
  END LOOP;
END $$;
