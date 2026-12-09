-- =====================================================================
-- 학원관리 SaaS (sigma) — 초기 스키마 초안
-- 대상: PostgreSQL 18
-- 문서: 03_design/02_data-model/01_data-model.md
-- ※ 구현 기준 파일: 05_src/src/main/resources/db/migration/V1__init.sql
--   이 초안은 설계 검토용이며, 이후 변경은 마이그레이션 파일에서 합니다.
--
-- 규칙
--  - PK: uuid DEFAULT uuidv7()                         (CL-010)
--  - 테넌트 데이터: tenant_id NOT NULL + RLS             (CL-011)
--  - 개인정보: *_enc(bytea, AES-256-GCM) + *_hash(HMAC) (CL-012)
--  - 코드값: text + CHECK 제약 (PostgreSQL ENUM 타입은 쓰지 않음)
--  - 금액: bigint (원 단위, KRW)
--  - 시각: timestamptz / 날짜: date
-- =====================================================================

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- ---------------------------------------------------------------------
-- 공통: updated_at 자동 갱신
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_updated_at() RETURNS trigger AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- =====================================================================
-- 1. 플랫폼 영역 (테넌트 무관)
-- =====================================================================

CREATE TABLE plan (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    code            text NOT NULL UNIQUE,                  -- BASIC / STANDARD / PREMIUM
    name            text NOT NULL,
    monthly_price   bigint NOT NULL CHECK (monthly_price >= 0),
    yearly_price    bigint NOT NULL CHECK (yearly_price >= 0),
    is_public       boolean NOT NULL DEFAULT true,
    sort_order      int NOT NULL DEFAULT 0,
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RETIRED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE plan IS '요금제 (FR-PA-010)';

CREATE TABLE plan_feature (
    plan_id         uuid NOT NULL REFERENCES plan(id),
    feature_code    text NOT NULL,                         -- 예: STUDENT_LIMIT, STAFF_LIMIT, CONSULTATION, LEARNING, CHECKIN, PAYROLL, MULTI_BRANCH
    enabled         boolean NOT NULL DEFAULT true,
    limit_value     int,                                   -- NULL = 무제한
    PRIMARY KEY (plan_id, feature_code)
);
COMMENT ON TABLE plan_feature IS '요금제별 기능 플래그·한도 (NFR-TEN-004)';

CREATE TABLE user_account (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    login_id            text UNIQUE,
    email               text UNIQUE,
    password_hash       text,                              -- 소셜 전용 계정은 NULL
    name                text NOT NULL,
    phone_enc           bytea,
    phone_hash          text,
    kakao_id            text UNIQUE,
    mfa_enabled         boolean NOT NULL DEFAULT false,
    mfa_secret_enc      bytea,
    status              text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','LOCKED','DORMANT','WITHDRAWN')),
    failed_login_count  int NOT NULL DEFAULT 0,
    locked_until        timestamptz,
    last_login_at       timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CHECK (login_id IS NOT NULL OR email IS NOT NULL OR kakao_id IS NOT NULL)
);
CREATE INDEX ix_user_account_phone_hash ON user_account (phone_hash);
COMMENT ON TABLE user_account IS '전역 사용자 계정. 한 계정이 여러 학원에 소속될 수 있음 (FR-CM-007)';

CREATE TABLE platform_operator (
    user_id         uuid PRIMARY KEY REFERENCES user_account(id),
    role            text NOT NULL CHECK (role IN ('SUPER_ADMIN','OPERATOR','CS','FINANCE')),
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE platform_operator IS '플랫폼 운영자 (FR-PA-023)';

CREATE TABLE terms (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    type            text NOT NULL CHECK (type IN ('SERVICE','PRIVACY','MARKETING','CHILD_PRIVACY')),
    version         text NOT NULL,
    content         text NOT NULL,
    required        boolean NOT NULL DEFAULT true,
    effective_at    timestamptz NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (type, version)
);

CREATE TABLE terms_agreement (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    user_id         uuid NOT NULL REFERENCES user_account(id),
    terms_id        uuid NOT NULL REFERENCES terms(id),
    agreed          boolean NOT NULL,
    agreed_at       timestamptz NOT NULL DEFAULT now(),
    ip_address      inet,
    UNIQUE (user_id, terms_id)
);
COMMENT ON TABLE terms_agreement IS '약관 동의 이력 (FR-CM-008, FR-PA-025)';

CREATE TABLE tenant (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    name                text NOT NULL,
    business_no         text,                              -- 사업자등록번호
    academy_reg_no      text,                              -- 학원 등록번호
    owner_user_id       uuid NOT NULL REFERENCES user_account(id),
    status              text NOT NULL DEFAULT 'TRIAL'
                        CHECK (status IN ('TRIAL','ACTIVE','PAST_DUE','SUSPENDED','CANCELED')),
    trial_ends_at       timestamptz,
    canceled_at         timestamptz,
    data_purge_at       timestamptz,                       -- 해지 + 30일 (FR-AC-105)
    allow_impersonation boolean NOT NULL DEFAULT false,    -- 대리 접속 동의 (FR-PA-004)
    logo_url            text,
    settings            jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_tenant_status ON tenant (status);
COMMENT ON TABLE tenant IS '테넌트 = 학원 (FR-CM-001, FR-PA-002~003)';

CREATE TABLE tenant_status_history (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    from_status     text,
    to_status       text NOT NULL,
    reason          text,
    changed_by      uuid REFERENCES user_account(id),
    created_at      timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------
-- 구독·빌링 (플랫폼 ↔ 학원)
-- ---------------------------------------------------------------------
CREATE TABLE coupon (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    code            text NOT NULL UNIQUE,
    name            text NOT NULL,
    discount_type   text NOT NULL CHECK (discount_type IN ('RATE','AMOUNT','TRIAL_EXTENSION')),
    discount_value  bigint NOT NULL CHECK (discount_value > 0),  -- RATE: %, AMOUNT: 원, TRIAL_EXTENSION: 일
    duration_months int,                                   -- 할인 적용 개월 수, NULL = 1회
    max_redemptions int,
    valid_from      timestamptz NOT NULL,
    valid_to        timestamptz,
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE coupon IS '구독 쿠폰·프로모션 (FR-PA-012)';

CREATE TABLE subscription (
    id                      uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id               uuid NOT NULL REFERENCES tenant(id),
    plan_id                 uuid NOT NULL REFERENCES plan(id),
    billing_cycle           text NOT NULL CHECK (billing_cycle IN ('MONTHLY','YEARLY')),
    price                   bigint NOT NULL,               -- 가입 시점 가격 고정 (FR-PA-011)
    status                  text NOT NULL CHECK (status IN ('TRIAL','ACTIVE','PAST_DUE','SUSPENDED','CANCELED')),
    current_period_start    timestamptz NOT NULL,
    current_period_end      timestamptz NOT NULL,
    next_plan_id            uuid REFERENCES plan(id),      -- 다운그레이드 예약 (FR-AC-103)
    cancel_at_period_end    boolean NOT NULL DEFAULT false,
    canceled_at             timestamptz,
    pg_provider             text,
    billing_key_enc         bytea,                         -- 카드정보는 저장하지 않음 (NFR-SEC-005)
    card_display            text,                          -- 예: '신한 ****1234'
    coupon_id               uuid REFERENCES coupon(id),
    created_at              timestamptz NOT NULL DEFAULT now(),
    updated_at              timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE subscription ADD CONSTRAINT uq_subscription_tenant_id UNIQUE (tenant_id, id);
CREATE UNIQUE INDEX ux_subscription_tenant_live ON subscription (tenant_id) WHERE status <> 'CANCELED';
CREATE INDEX ix_subscription_period_end ON subscription (current_period_end) WHERE status IN ('ACTIVE','PAST_DUE');
COMMENT ON TABLE subscription IS '학원 구독. 학원당 유효 구독은 1개';

CREATE TABLE coupon_redemption (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    coupon_id       uuid NOT NULL REFERENCES coupon(id),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    redeemed_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (coupon_id, tenant_id)
);

CREATE TABLE subscription_invoice (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    subscription_id uuid NOT NULL,
    period_start    timestamptz NOT NULL,
    period_end      timestamptz NOT NULL,
    supply_amount   bigint NOT NULL,
    discount_amount bigint NOT NULL DEFAULT 0,
    vat_amount      bigint NOT NULL,
    total_amount    bigint NOT NULL,
    status          text NOT NULL CHECK (status IN ('PENDING','PAID','FAILED','REFUNDED','PARTIALLY_REFUNDED','VOID')),
    due_at          timestamptz NOT NULL,
    paid_at         timestamptz,
    next_retry_at   timestamptz,                           -- 1·3·7일 재시도 (FR-PA-014)
    retry_count     int NOT NULL DEFAULT 0,
    tax_invoice_no  text,                                  -- 세금계산서 (FR-PA-016)
    FOREIGN KEY (tenant_id, subscription_id) REFERENCES subscription(tenant_id, id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (subscription_id, period_start),
    UNIQUE (tenant_id, id)
);
CREATE INDEX ix_sub_invoice_retry ON subscription_invoice (next_retry_at) WHERE status = 'FAILED';

CREATE TABLE subscription_payment (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    invoice_id          uuid NOT NULL,
    attempt_no          int NOT NULL,
    amount              bigint NOT NULL,
    status              text NOT NULL CHECK (status IN ('SUCCEEDED','FAILED','CANCELED','REFUNDED')),
    pg_provider         text NOT NULL,
    pg_tx_id            text,
    failure_code        text,
    failure_message     text,
    idempotency_key     text NOT NULL UNIQUE,              -- NFR-INT-003
    refunded_amount     bigint NOT NULL DEFAULT 0,
    processed_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (invoice_id, attempt_no),
    FOREIGN KEY (tenant_id, invoice_id) REFERENCES subscription_invoice(tenant_id, id)
);

CREATE TABLE message_point_ledger (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    type            text NOT NULL CHECK (type IN ('CHARGE','GRANT','USE','REFUND','EXPIRE')),
    amount          bigint NOT NULL,                       -- 증가 +, 차감 -
    balance_after   bigint NOT NULL CHECK (balance_after >= 0),
    ref_type        text,                                  -- MESSAGE_SEND, SUBSCRIPTION_PAYMENT ...
    ref_id          uuid,
    memo            text,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_point_ledger_tenant ON message_point_ledger (tenant_id, created_at DESC);
COMMENT ON TABLE message_point_ledger IS 'SMS/알림톡 포인트 원장. 잔액 = 최신 행의 balance_after (FR-PA-017, FR-AC-071)';

-- ---------------------------------------------------------------------
-- 고객지원
-- ---------------------------------------------------------------------
CREATE TABLE platform_notice (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    title           text NOT NULL,
    content         text NOT NULL,
    target_plan_codes text[],                              -- NULL = 전체 (FR-PA-020)
    is_pinned       boolean NOT NULL DEFAULT false,
    published_at    timestamptz,
    author_id       uuid NOT NULL REFERENCES user_account(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE support_ticket (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    requester_id    uuid NOT NULL REFERENCES user_account(id),
    category        text NOT NULL,
    title           text NOT NULL,
    status          text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','IN_PROGRESS','ANSWERED','CLOSED')),
    assignee_id     uuid REFERENCES user_account(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);

CREATE TABLE support_ticket_message (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    ticket_id       uuid NOT NULL,
    author_id       uuid NOT NULL REFERENCES user_account(id),
    is_operator     boolean NOT NULL,
    content         text NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, ticket_id) REFERENCES support_ticket(tenant_id, id)
);

CREATE TABLE faq (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    category        text NOT NULL,
    question        text NOT NULL,
    answer          text NOT NULL,
    sort_order      int NOT NULL DEFAULT 0,
    is_published    boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------
-- 감사 로그 (월별 파티션, 최소 2년 보관 — NFR-SEC-007)
-- ---------------------------------------------------------------------
CREATE TABLE audit_log (
    id                  uuid NOT NULL DEFAULT uuidv7(),
    created_at          timestamptz NOT NULL DEFAULT now(),
    tenant_id           uuid,                              -- 플랫폼 작업은 NULL
    actor_user_id       uuid,
    actor_type          text NOT NULL CHECK (actor_type IN ('USER','OPERATOR','SYSTEM')),
    impersonator_id     uuid,                              -- 대리 접속한 운영자 (FR-PA-004)
    action              text NOT NULL,                     -- LOGIN, PERMISSION_CHANGE, PII_VIEW, PII_EXPORT, REFUND ...
    target_type         text,
    target_id           uuid,
    detail              jsonb,
    ip_address          inet,
    user_agent          text,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);
CREATE TABLE audit_log_default PARTITION OF audit_log DEFAULT;
CREATE INDEX ix_audit_log_tenant ON audit_log (tenant_id, created_at DESC);
CREATE INDEX ix_audit_log_actor ON audit_log (actor_user_id, created_at DESC);
COMMENT ON TABLE audit_log IS '감사 로그 (FR-PA-024). 월별 파티션은 배치로 미리 생성';

-- ---------------------------------------------------------------------
-- 이벤트 아웃박스 (알림 발송 등 비동기 처리)
-- ---------------------------------------------------------------------
CREATE TABLE outbox_event (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid,
    aggregate_type  text NOT NULL,
    aggregate_id    uuid NOT NULL,
    event_type      text NOT NULL,
    payload         jsonb NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    published_at    timestamptz
);
CREATE INDEX ix_outbox_unpublished ON outbox_event (created_at) WHERE published_at IS NULL;

-- =====================================================================
-- 2. 테넌트 영역 — 조직·권한
-- =====================================================================

CREATE TABLE branch (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    name            text NOT NULL,
    address         text,
    phone           text,
    is_default      boolean NOT NULL DEFAULT false,
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CLOSED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX ux_branch_default ON branch (tenant_id) WHERE is_default;
COMMENT ON TABLE branch IS '지점. 모든 학원은 기본 지점 1개를 가짐 (CL-004)';

CREATE TABLE tenant_pg_account (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    provider        text NOT NULL,
    merchant_id     text NOT NULL,
    credentials_enc bytea,
    status          text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACTIVE','DISABLED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, provider)
);
COMMENT ON TABLE tenant_pg_account IS '학원별 PG 가맹점(MID) — 수강료 결제용 (CL-001)';

CREATE TABLE tenant_role (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    code            text NOT NULL,                         -- OWNER, MANAGER, STAFF, TEACHER, GUARDIAN, STUDENT, 사용자 정의
    name            text NOT NULL,
    is_system       boolean NOT NULL DEFAULT false,        -- 기본 역할은 삭제 불가
    data_scope      text NOT NULL DEFAULT 'ALL' CHECK (data_scope IN ('ALL','BRANCH','ASSIGNED','SELF')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

CREATE TABLE tenant_role_permission (
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    role_id         uuid NOT NULL,
    permission_code text NOT NULL,                         -- 예: STUDENT_READ, STUDENT_WRITE, BILLING_WRITE, MESSAGE_SEND
    PRIMARY KEY (role_id, permission_code),
    FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE tenant_role_permission IS '역할별 권한 (FR-AC-081)';

CREATE TABLE tenant_member (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    user_id         uuid NOT NULL REFERENCES user_account(id),
    role_id         uuid NOT NULL,
    display_name    text NOT NULL,
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED','LEFT')),
    joined_on       date NOT NULL DEFAULT current_date,
    left_on         date,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, user_id),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role(tenant_id, id)
);
COMMENT ON TABLE tenant_member IS '학원 소속 사용자 (원장·직원·강사·학부모·학생)';

CREATE TABLE tenant_member_branch (
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    member_id       uuid NOT NULL,
    branch_id       uuid NOT NULL,
    PRIMARY KEY (member_id, branch_id),
    FOREIGN KEY (tenant_id, member_id) REFERENCES tenant_member(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id)
);

CREATE TABLE invitation (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    role_id         uuid NOT NULL,
    target_name     text NOT NULL,
    target_phone_enc bytea,
    target_email    text,
    link_ref_type   text CHECK (link_ref_type IN ('GUARDIAN','STUDENT')),  -- 수락 시 연결할 대상
    link_ref_id     uuid,
    token_hash      text NOT NULL UNIQUE,
    expires_at      timestamptz NOT NULL,                  -- 생성 + 72시간 (FR-CM-006)
    accepted_at     timestamptz,
    accepted_user_id uuid REFERENCES user_account(id),
    invited_by      uuid NOT NULL REFERENCES user_account(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role(tenant_id, id)
);

-- =====================================================================
-- 3. 테넌트 영역 — 학생·상담
-- =====================================================================

CREATE TABLE student (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    branch_id       uuid NOT NULL,
    student_no      text NOT NULL,                         -- 학원 내 학생 번호 (키패드 등하원에도 사용)
    name            text NOT NULL,
    birth_date_enc  bytea,
    gender          text CHECK (gender IN ('M','F')),
    school_name     text,
    grade           text,                                  -- 예: 초5, 중2, 고1
    phone_enc       bytea,
    phone_hash      text,
    phone_last4     char(4),
    status          text NOT NULL DEFAULT 'ENROLLED' CHECK (status IN ('ENROLLED','PAUSED','WITHDRAWN')),
    enrolled_on     date NOT NULL DEFAULT current_date,
    withdrawn_on    date,
    withdraw_reason text,
    checkin_token   text UNIQUE,                           -- QR 등하원 (FR-AC-041)
    user_id         uuid REFERENCES user_account(id),      -- 학생 계정 (선택, CL-006)
    memo            text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, student_no),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id)
);
CREATE INDEX ix_student_status ON student (tenant_id, branch_id, status);
CREATE INDEX ix_student_name ON student (tenant_id, name);
CREATE INDEX ix_student_phone_hash ON student (tenant_id, phone_hash);
CREATE INDEX ix_student_phone_last4 ON student (tenant_id, phone_last4);
COMMENT ON TABLE student IS '학생 (FR-AC-010~016). 학생 수 한도는 status=ENROLLED 기준';

CREATE TABLE student_status_history (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    from_status     text,
    to_status       text NOT NULL,
    effective_on    date NOT NULL,
    reason          text,
    changed_by      uuid REFERENCES user_account(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);

CREATE TABLE guardian (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    name                text NOT NULL,
    phone_enc           bytea NOT NULL,
    phone_hash          text NOT NULL,
    phone_last4         char(4),
    user_id             uuid REFERENCES user_account(id),  -- 포털 가입 시 연결
    receive_info        boolean NOT NULL DEFAULT true,     -- 정보성 알림 수신 (FR-PT-008)
    receive_marketing   boolean NOT NULL DEFAULT false,    -- 광고성 알림 수신
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, phone_hash),
    UNIQUE (tenant_id, id)
);
COMMENT ON TABLE guardian IS '보호자(학부모). 같은 보호자에 연결된 학생들이 형제·자매 (FR-AC-015)';

CREATE TABLE student_guardian (
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    guardian_id     uuid NOT NULL,
    relation        text NOT NULL CHECK (relation IN ('MOTHER','FATHER','GRANDPARENT','OTHER')),
    is_primary      boolean NOT NULL DEFAULT false,        -- 청구·알림 기본 수신자
    PRIMARY KEY (student_id, guardian_id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, guardian_id) REFERENCES guardian(tenant_id, id)
);
CREATE UNIQUE INDEX ux_student_primary_guardian ON student_guardian (student_id) WHERE is_primary;
CREATE INDEX ix_student_guardian_guardian ON student_guardian (guardian_id);

CREATE TABLE consultation_lead (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    branch_id           uuid NOT NULL,
    student_name        text NOT NULL,
    guardian_name       text,
    phone_enc           bytea NOT NULL,
    phone_hash          text NOT NULL,
    school_name         text,
    grade               text,
    interest            text,                              -- 관심 과목
    source              text,                              -- 유입 경로: 지인소개, 블로그, 전단지 ...
    status              text NOT NULL DEFAULT 'NEW'
                        CHECK (status IN ('NEW','SCHEDULED','CONSULTED','CONVERTED','LOST')),
    scheduled_at        timestamptz,
    assignee_member_id  uuid,
    converted_student_id uuid,
    lost_reason         text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id),
    FOREIGN KEY (tenant_id, assignee_member_id) REFERENCES tenant_member(tenant_id, id),
    FOREIGN KEY (tenant_id, converted_student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_lead_status ON consultation_lead (tenant_id, status, scheduled_at);
COMMENT ON TABLE consultation_lead IS '신규 상담 문의 (FR-AC-020, FR-AC-022)';

CREATE TABLE consultation_note (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    lead_id             uuid,
    student_id          uuid,
    counselor_member_id uuid NOT NULL,
    consulted_at        timestamptz NOT NULL,
    channel             text NOT NULL CHECK (channel IN ('VISIT','PHONE','MESSAGE','ONLINE')),
    content             text NOT NULL,
    next_contact_on     date,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CHECK (num_nonnulls(lead_id, student_id) = 1),
    FOREIGN KEY (tenant_id, lead_id) REFERENCES consultation_lead(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, counselor_member_id) REFERENCES tenant_member(tenant_id, id)
);
CREATE INDEX ix_consult_note_student ON consultation_note (tenant_id, student_id, consulted_at DESC);
COMMENT ON TABLE consultation_note IS '상담 기록 — 신규(lead) 또는 재원생(student) 중 하나 (FR-AC-021)';

-- =====================================================================
-- 4. 테넌트 영역 — 수업
-- =====================================================================

CREATE TABLE subject (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    name            text NOT NULL,
    sort_order      int NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, name),
    UNIQUE (tenant_id, id)
);

CREATE TABLE course (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    subject_id      uuid NOT NULL,
    name            text NOT NULL,                         -- 예: 중2 수학 심화
    textbook        text,
    description     text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, subject_id) REFERENCES subject(tenant_id, id)
);
COMMENT ON TABLE course IS '과정·교재 (FR-AC-030)';

CREATE TABLE classroom (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    branch_id       uuid NOT NULL,
    name            text NOT NULL,
    capacity        int,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (branch_id, name),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id)
);

CREATE TABLE class_group (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    branch_id           uuid NOT NULL,
    course_id           uuid NOT NULL,
    name                text NOT NULL,                     -- 반 이름
    teacher_member_id   uuid,
    capacity            int CHECK (capacity > 0),
    start_date          date NOT NULL,
    end_date            date,
    billing_type        text NOT NULL DEFAULT 'MONTHLY' CHECK (billing_type IN ('MONTHLY','SESSION','PERIOD')),  -- CL-005
    tuition_amount      bigint NOT NULL DEFAULT 0 CHECK (tuition_amount >= 0),                                     -- FR-AC-060
    status              text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CLOSED')),
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (end_date IS NULL OR end_date >= start_date),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id),
    FOREIGN KEY (tenant_id, course_id) REFERENCES course(tenant_id, id),
    FOREIGN KEY (tenant_id, teacher_member_id) REFERENCES tenant_member(tenant_id, id)
);
CREATE INDEX ix_class_group_teacher ON class_group (tenant_id, teacher_member_id) WHERE status = 'ACTIVE';
COMMENT ON TABLE class_group IS '반 (FR-AC-031). class는 예약어라 class_group으로 명명';

CREATE TABLE class_schedule (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    class_group_id  uuid NOT NULL,
    day_of_week     smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),   -- ISO: 1=월 ~ 7=일
    start_time      time NOT NULL,
    end_time        time NOT NULL,
    classroom_id    uuid,
    valid_from      date NOT NULL,
    valid_to        date,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (end_time > start_time),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, classroom_id) REFERENCES classroom(tenant_id, id)
);
COMMENT ON TABLE class_schedule IS '반의 주간 반복 시간표 규칙. 실제 회차는 lesson으로 생성';

CREATE TABLE lesson (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    class_group_id      uuid NOT NULL,
    starts_at           timestamptz NOT NULL,
    ends_at             timestamptz NOT NULL,
    classroom_id        uuid,
    teacher_member_id   uuid,
    type                text NOT NULL DEFAULT 'REGULAR' CHECK (type IN ('REGULAR','MAKEUP','EXTRA')),
    status              text NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('SCHEDULED','DONE','CANCELED')),
    original_lesson_id  uuid,                              -- 보강의 원 수업 (FR-AC-034)
    cancel_reason       text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (ends_at > starts_at),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id),
    FOREIGN KEY (tenant_id, classroom_id) REFERENCES classroom(tenant_id, id),
    FOREIGN KEY (tenant_id, teacher_member_id) REFERENCES tenant_member(tenant_id, id),
    FOREIGN KEY (tenant_id, original_lesson_id) REFERENCES lesson(tenant_id, id)
);
CREATE INDEX ix_lesson_class_time ON lesson (tenant_id, class_group_id, starts_at);
-- 시간표 충돌 검사용 (FR-AC-033: 충돌 시 '경고'이므로 제약이 아닌 조회 인덱스로 둠)
CREATE INDEX ix_lesson_classroom_range ON lesson USING gist (classroom_id, tstzrange(starts_at, ends_at)) WHERE status <> 'CANCELED';
CREATE INDEX ix_lesson_teacher_range   ON lesson USING gist (teacher_member_id, tstzrange(starts_at, ends_at)) WHERE status <> 'CANCELED';
COMMENT ON TABLE lesson IS '수업 회차. 출결의 기준 단위';

CREATE TABLE enrollment (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    class_group_id  uuid NOT NULL,
    start_date      date NOT NULL,
    end_date        date,                                  -- NULL = 수강 중
    end_reason      text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (end_date IS NULL OR end_date >= start_date),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id),
    -- 같은 학생이 같은 반에 기간이 겹치게 배정되지 않도록 (FR-AC-032)
    CONSTRAINT ex_enrollment_period EXCLUDE USING gist (
        student_id WITH =,
        class_group_id WITH =,
        daterange(start_date, end_date, '[]') WITH &&
    )
);
CREATE INDEX ix_enrollment_class ON enrollment (tenant_id, class_group_id) WHERE end_date IS NULL;
CREATE INDEX ix_enrollment_student ON enrollment (tenant_id, student_id);
COMMENT ON TABLE enrollment IS '수강(반 배정) 이력 (FR-AC-032)';

-- =====================================================================
-- 5. 테넌트 영역 — 출결·학습
-- =====================================================================

CREATE TABLE attendance (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    lesson_id       uuid NOT NULL,
    student_id      uuid NOT NULL,
    status          text NOT NULL CHECK (status IN ('PRESENT','LATE','ABSENT','EARLY_LEAVE','EXCUSED')),
    memo            text,
    checked_by      uuid,
    checked_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (lesson_id, student_id),
    FOREIGN KEY (tenant_id, lesson_id) REFERENCES lesson(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, checked_by) REFERENCES tenant_member(tenant_id, id)
);
CREATE INDEX ix_attendance_student ON attendance (tenant_id, student_id, checked_at DESC);
COMMENT ON TABLE attendance IS '수업 출결 (FR-AC-040, FR-AC-043)';

CREATE TABLE checkin_log (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    branch_id       uuid NOT NULL,
    student_id      uuid NOT NULL,
    direction       text NOT NULL CHECK (direction IN ('IN','OUT')),
    method          text NOT NULL CHECK (method IN ('QR','KEYPAD','MANUAL')),
    checked_at      timestamptz NOT NULL DEFAULT now(),
    notified_at     timestamptz,                           -- 학부모 알림 발송 시각 (FR-AC-042)
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_checkin_student ON checkin_log (tenant_id, student_id, checked_at DESC);
COMMENT ON TABLE checkin_log IS '등하원 기록 (FR-AC-041)';

CREATE TABLE assignment (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    class_group_id  uuid NOT NULL,
    title           text NOT NULL,
    description     text,
    due_at          timestamptz,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES tenant_member(tenant_id, id)
);

CREATE TABLE assignment_submission (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    assignment_id   uuid NOT NULL,
    student_id      uuid NOT NULL,
    status          text NOT NULL DEFAULT 'NOT_SUBMITTED' CHECK (status IN ('NOT_SUBMITTED','SUBMITTED','COMPLETED','INCOMPLETE')),
    submitted_at    timestamptz,
    feedback        text,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (assignment_id, student_id),
    FOREIGN KEY (tenant_id, assignment_id) REFERENCES assignment(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
COMMENT ON TABLE assignment_submission IS '과제 제출 (FR-AC-050)';

CREATE TABLE exam (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    class_group_id  uuid NOT NULL,
    name            text NOT NULL,
    exam_date       date NOT NULL,
    max_score       numeric(6,2) NOT NULL DEFAULT 100,
    show_rank       boolean NOT NULL DEFAULT false,        -- 포털 석차 공개 (FR-PT-004)
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id)
);

CREATE TABLE exam_score (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    exam_id         uuid NOT NULL,
    student_id      uuid NOT NULL,
    score           numeric(6,2),                          -- NULL = 미응시
    comment         text,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (exam_id, student_id),
    FOREIGN KEY (tenant_id, exam_id) REFERENCES exam(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
COMMENT ON TABLE exam_score IS '시험 점수. 평균·석차는 조회 시 윈도 함수로 계산 (FR-AC-051)';

CREATE TABLE learning_report (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    report_month    date NOT NULL CHECK (extract(day FROM report_month) = 1),
    content         jsonb NOT NULL,                        -- 출결·과제·성적 요약 스냅샷
    teacher_comment text,
    status          text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED')),
    published_at    timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (student_id, report_month),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
COMMENT ON TABLE learning_report IS '월간 학습 리포트 (FR-AC-052)';

-- =====================================================================
-- 6. 테넌트 영역 — 수납
-- =====================================================================

CREATE TABLE discount_policy (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    name            text NOT NULL,
    kind            text NOT NULL CHECK (kind IN ('SIBLING','LONG_TERM','MANUAL')),
    discount_type   text NOT NULL CHECK (discount_type IN ('RATE','AMOUNT')),
    discount_value  bigint NOT NULL CHECK (discount_value > 0),
    active          boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (discount_type <> 'RATE' OR discount_value <= 100)
);

CREATE TABLE student_discount (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    discount_policy_id  uuid NOT NULL,
    class_group_id      uuid,                              -- NULL = 모든 반에 적용
    valid_from          date NOT NULL,
    valid_to            date,
    created_at          timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, discount_policy_id) REFERENCES discount_policy(tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id)
);
COMMENT ON TABLE student_discount IS '학생별 할인 적용 (FR-AC-060)';

-- 학생별 수강료 (V4__student_tuition.sql). 월 일괄 청구의 금액 기준이며 class_group.tuition_amount는 배정 시 초깃값
CREATE TABLE student_tuition (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    student_id          uuid NOT NULL,
    class_group_id      uuid,                              -- NULL = 반과 무관한 항목 (특강·교재비 등)
    enrollment_id       uuid,
    name                text NOT NULL,
    billing_type        text NOT NULL DEFAULT 'MONTHLY' CHECK (billing_type IN ('MONTHLY','SESSION','PERIOD')),
    amount              bigint NOT NULL CHECK (amount >= 0),
    discount_amount     bigint NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),   -- 학생 개별 할인
    discount_reason     text,
    start_month         date NOT NULL,
    end_month           date,                              -- NULL = 계속 청구
    memo                text,
    created_by          uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (discount_amount <= amount),
    CHECK (extract(day FROM start_month) = 1),
    CHECK (end_month IS NULL OR (extract(day FROM end_month) = 1 AND end_month >= start_month)),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id),
    FOREIGN KEY (tenant_id, enrollment_id) REFERENCES enrollment(tenant_id, id),
    CONSTRAINT ex_student_tuition_class_period EXCLUDE USING gist (
        student_id WITH =, class_group_id WITH =, daterange(start_month, end_month, '[]') WITH &&
    ) WHERE (class_group_id IS NOT NULL)
);

CREATE TABLE invoice (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    branch_id           uuid NOT NULL,
    student_id          uuid NOT NULL,
    invoice_no          text NOT NULL,                     -- 예: 2026-03-00012
    billing_month       date,                              -- 월정액 청구 대상월(1일)
    source              text NOT NULL CHECK (source IN ('MONTHLY_BATCH','MANUAL')),
    title               text NOT NULL,
    gross_amount        bigint NOT NULL CHECK (gross_amount >= 0),
    discount_amount     bigint NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),
    total_amount        bigint NOT NULL CHECK (total_amount >= 0),
    paid_amount         bigint NOT NULL DEFAULT 0,
    refunded_amount     bigint NOT NULL DEFAULT 0,
    status              text NOT NULL DEFAULT 'UNPAID'
                        CHECK (status IN ('UNPAID','PARTIAL','PAID','CANCELED','REFUNDED','PARTIALLY_REFUNDED')),
    due_date            date NOT NULL,
    issued_at           timestamptz NOT NULL DEFAULT now(),
    sent_at             timestamptz,
    pay_link_token      text UNIQUE,                       -- 학부모 결제 링크 (FR-AC-062)
    last_reminded_at    timestamptz,                       -- 미납 독촉 (FR-AC-064)
    created_by          uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, invoice_no),
    UNIQUE (tenant_id, id),
    CHECK (total_amount = gross_amount - discount_amount),
    CHECK (source <> 'MONTHLY_BATCH' OR billing_month IS NOT NULL),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branch(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
-- 일괄 청구 멱등성: 같은 학생·같은 월의 일괄 청구는 1건 (FR-AC-061, NFR-PRF-003)
CREATE UNIQUE INDEX ux_invoice_monthly_batch ON invoice (tenant_id, student_id, billing_month)
    WHERE source = 'MONTHLY_BATCH' AND status <> 'CANCELED';
CREATE INDEX ix_invoice_unpaid ON invoice (tenant_id, due_date) WHERE status IN ('UNPAID','PARTIAL');
CREATE INDEX ix_invoice_student ON invoice (tenant_id, student_id, issued_at DESC);
COMMENT ON TABLE invoice IS '수강료 청구서 (FR-AC-061~064)';

CREATE TABLE invoice_item (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    invoice_id      uuid NOT NULL,
    student_tuition_id uuid,                               -- 이 항목을 만든 학생 수강료 (V4)
    class_group_id  uuid,
    description     text NOT NULL,
    quantity        int NOT NULL DEFAULT 1 CHECK (quantity > 0),
    unit_price      bigint NOT NULL,
    discount_amount bigint NOT NULL DEFAULT 0,
    amount          bigint NOT NULL,
    discount_detail jsonb,                                 -- 적용된 할인 정책 스냅샷
    CHECK (amount = quantity * unit_price - discount_amount),
    FOREIGN KEY (tenant_id, invoice_id) REFERENCES invoice(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, student_tuition_id) REFERENCES student_tuition(tenant_id, id),
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id)
);

CREATE TABLE tuition_payment (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    invoice_id          uuid NOT NULL,
    method              text NOT NULL CHECK (method IN ('CARD','EASY_PAY','VIRTUAL_ACCOUNT','TRANSFER','CASH')),
    channel             text NOT NULL CHECK (channel IN ('ONLINE','OFFLINE')),   -- 오프라인 수동 수납 (FR-AC-063)
    amount              bigint NOT NULL CHECK (amount > 0),
    status              text NOT NULL CHECK (status IN ('PENDING','PAID','FAILED','CANCELED','PARTIALLY_REFUNDED','REFUNDED')),
    pg_provider         text,
    pg_tx_id            text,
    idempotency_key     text UNIQUE,
    payer_name          text,
    received_by         uuid,                              -- 오프라인 수납 처리 직원
    receipt_no          text,
    paid_at             timestamptz,
    refunded_amount     bigint NOT NULL DEFAULT 0,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (channel <> 'ONLINE' OR pg_provider IS NOT NULL),
    FOREIGN KEY (tenant_id, invoice_id) REFERENCES invoice(tenant_id, id),
    FOREIGN KEY (tenant_id, received_by) REFERENCES tenant_member(tenant_id, id)
);
CREATE UNIQUE INDEX ux_tuition_payment_pg_tx ON tuition_payment (pg_provider, pg_tx_id) WHERE pg_tx_id IS NOT NULL;
CREATE INDEX ix_tuition_payment_invoice ON tuition_payment (tenant_id, invoice_id);
COMMENT ON TABLE tuition_payment IS '수강료 결제 (FR-AC-062~063, FR-PT-005)';

CREATE TABLE refund (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    payment_id          uuid NOT NULL,
    reason              text NOT NULL,
    calculated_amount   bigint NOT NULL,                   -- 학원법 기준 자동 계산값 (FR-AC-065)
    calc_detail         jsonb NOT NULL,                    -- 계산 근거 (총 수업일수, 경과일수, 적용 기준)
    approved_amount     bigint CHECK (approved_amount >= 0),  -- 직원 확정 금액
    status              text NOT NULL DEFAULT 'REQUESTED' CHECK (status IN ('REQUESTED','APPROVED','COMPLETED','REJECTED','FAILED')),
    processed_by        uuid,
    processed_at        timestamptz,
    pg_refund_tx_id     text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, payment_id) REFERENCES tuition_payment(tenant_id, id),
    FOREIGN KEY (tenant_id, processed_by) REFERENCES tenant_member(tenant_id, id)
);

-- =====================================================================
-- 7. 테넌트 영역 — 커뮤니케이션
-- =====================================================================

CREATE TABLE message_template (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    channel             text NOT NULL CHECK (channel IN ('SMS','LMS','ALIMTALK')),
    name                text NOT NULL,
    content             text NOT NULL,                     -- 치환 변수: #{학생명}, #{청구금액} ...
    alimtalk_template_code text,                           -- 카카오 승인 템플릿 코드
    is_ad               boolean NOT NULL DEFAULT false,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (channel <> 'ALIMTALK' OR alimtalk_template_code IS NOT NULL)
);

CREATE TABLE message_send (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    channel         text NOT NULL CHECK (channel IN ('SMS','LMS','ALIMTALK')),
    trigger_type    text NOT NULL CHECK (trigger_type IN ('MANUAL','AUTO')),   -- AUTO = 알림 규칙 (등하원, 미납 등)
    event_code      text,
    template_id     uuid,
    is_ad           boolean NOT NULL DEFAULT false,        -- 광고성: 야간 발송 차단 (FR-AC-074)
    content         text NOT NULL,
    scheduled_at    timestamptz,                           -- 예약 발송 (FR-AC-070)
    status          text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','SENDING','DONE','CANCELED','FAILED')),
    total_count     int NOT NULL DEFAULT 0,
    success_count   int NOT NULL DEFAULT 0,
    fail_count      int NOT NULL DEFAULT 0,
    points_reserved bigint NOT NULL DEFAULT 0,
    points_used     bigint NOT NULL DEFAULT 0,
    requested_by    uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, template_id) REFERENCES message_template(tenant_id, id),
    FOREIGN KEY (tenant_id, requested_by) REFERENCES tenant_member(tenant_id, id)
);
CREATE INDEX ix_message_send_queue ON message_send (scheduled_at) WHERE status = 'QUEUED';
CREATE INDEX ix_message_send_tenant ON message_send (tenant_id, created_at DESC);

CREATE TABLE message_recipient (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    message_send_id uuid NOT NULL,
    guardian_id     uuid,
    student_id      uuid,
    phone_enc       bytea NOT NULL,                        -- 발송 시점 번호 스냅샷
    rendered_content text,
    status          text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SENT','DELIVERED','FAILED')),
    fallback_sms    boolean NOT NULL DEFAULT false,        -- 알림톡 실패 → SMS 대체 (NFR-INT-002)
    vendor_msg_id   text,
    result_code     text,
    sent_at         timestamptz,
    FOREIGN KEY (tenant_id, message_send_id) REFERENCES message_send(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, guardian_id) REFERENCES guardian(tenant_id, id),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_message_recipient_send ON message_recipient (message_send_id, status);
COMMENT ON TABLE message_recipient IS '수신자별 발송 결과 (FR-AC-072)';

CREATE TABLE notification_rule (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    event_code      text NOT NULL CHECK (event_code IN ('CHECK_IN','CHECK_OUT','ABSENT','INVOICE_ISSUED','INVOICE_OVERDUE','LESSON_REMINDER','LESSON_CANCELED')),
    enabled         boolean NOT NULL DEFAULT false,
    template_id     uuid,
    options         jsonb NOT NULL DEFAULT '{}'::jsonb,    -- 예: {"overdueDays":3}, {"remindBeforeMinutes":60}
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, event_code),
    FOREIGN KEY (tenant_id, template_id) REFERENCES message_template(tenant_id, id)
);
COMMENT ON TABLE notification_rule IS '자동 알림 규칙 (FR-AC-102)';

CREATE TABLE notice (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    title           text NOT NULL,
    content         text NOT NULL,
    target_type     text NOT NULL DEFAULT 'ALL' CHECK (target_type IN ('ALL','CLASS')),
    is_pinned       boolean NOT NULL DEFAULT false,
    published_at    timestamptz,
    author_id       uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, author_id) REFERENCES tenant_member(tenant_id, id)
);

CREATE TABLE notice_target (
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    notice_id       uuid NOT NULL,
    class_group_id  uuid NOT NULL,
    PRIMARY KEY (notice_id, class_group_id),
    FOREIGN KEY (tenant_id, notice_id) REFERENCES notice(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, class_group_id) REFERENCES class_group(tenant_id, id)
);
COMMENT ON TABLE notice_target IS '반 대상 공지의 대상 반 (FR-AC-073)';

CREATE TABLE consultation_request (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    guardian_id     uuid,
    preferred_at    timestamptz,
    content         text NOT NULL,
    status          text NOT NULL DEFAULT 'REQUESTED' CHECK (status IN ('REQUESTED','SCHEDULED','DONE','CANCELED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, guardian_id) REFERENCES guardian(tenant_id, id)
);
COMMENT ON TABLE consultation_request IS '학부모 포털 상담 신청 (FR-PT-006)';

-- =====================================================================
-- 8. updated_at 트리거 일괄 적용
-- =====================================================================
DO $$
DECLARE r record;
BEGIN
    FOR r IN
        SELECT c.table_name
          FROM information_schema.columns c
          JOIN information_schema.tables t
            ON t.table_schema = c.table_schema AND t.table_name = c.table_name
         WHERE c.table_schema = current_schema()
           AND c.column_name = 'updated_at'
           AND t.table_type = 'BASE TABLE'
    LOOP
        EXECUTE format('CREATE TRIGGER trg_%1$s_updated_at BEFORE UPDATE ON %1$I
                        FOR EACH ROW EXECUTE FUNCTION set_updated_at()', r.table_name);
    END LOOP;
END $$;

-- =====================================================================
-- 9. 테넌트 격리 — Row-Level Security (CL-011, NFR-TEN-002)
--
--  애플리케이션은 트랜잭션마다 아래를 실행:
--      SET LOCAL app.tenant_id = '<tenant uuid>';
--  설정이 없으면 NULL과 비교되어 어떤 행도 보이지 않음(안전한 기본값).
--
--  RLS 제외 테이블
--   - tenant: 플랫폼 롤과 로그인 흐름에서 조회 (앱 롤에는 SELECT만 허용 예정)
--   - audit_log, outbox_event: tenant_id NULL 허용, INSERT 위주
-- =====================================================================
DO $$
DECLARE r record;
BEGIN
    FOR r IN
        SELECT c.table_name
          FROM information_schema.columns c
          JOIN information_schema.tables t
            ON t.table_schema = c.table_schema AND t.table_name = c.table_name
         WHERE c.table_schema = current_schema()
           AND c.column_name = 'tenant_id'
           AND t.table_type = 'BASE TABLE'
           AND c.table_name NOT IN ('audit_log', 'audit_log_default', 'outbox_event')
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', r.table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', r.table_name);
        EXECUTE format($p$CREATE POLICY tenant_isolation ON %I
                          USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
                          WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$,
                       r.table_name);
    END LOOP;
END $$;

-- =====================================================================
-- 10. DB 롤 (운영 환경에서는 인프라 코드로 생성, 여기서는 참고용)
--   sigma_app      : 일반 API. 테이블 소유자가 아니며 RLS 적용 대상
--   sigma_platform : 운영 콘솔·배치. BYPASSRLS
-- =====================================================================
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sigma_app') THEN
        CREATE ROLE sigma_app NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sigma_platform') THEN
        CREATE ROLE sigma_platform NOLOGIN BYPASSRLS;
    END IF;
END $$;

GRANT USAGE ON SCHEMA public TO sigma_app, sigma_platform;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO sigma_app, sigma_platform;
-- 이후 마이그레이션으로 만드는 테이블에도 같은 권한 부여
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO sigma_app, sigma_platform;
-- 감사 로그는 앱에서 수정·삭제 불가
REVOKE UPDATE, DELETE ON audit_log FROM sigma_app;
