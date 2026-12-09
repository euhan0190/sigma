-- =====================================================================
-- V7: 공통코드 (학원 설정 > 공통코드)
--  - 코드 그룹(header)과 코드(detail). 학원마다 따로 둔다 (RLS)
--  - 시스템 그룹(is_system): 업무 로직·DB 제약과 묶인 값(학생 상태, 출결 상태 등).
--    코드 추가·삭제·사용 중지는 막고 이름·순서·속성만 고칠 수 있다
--  - 일반 그룹: 학년·유입 경로처럼 학원이 자유롭게 고치는 값. 학원이 그룹을 새로 만들 수도 있다
--  - attr1/attr2: 화면 표시용 보조값 (상태 색상 tone, 출결 약칭 등)
--  - 화면에 하드코딩돼 있던 코드 목록을 기본값으로 옮기고, 기존 학원과 새 학원 모두에 넣는다
-- =====================================================================

CREATE TABLE common_code_group (
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    group_code      text NOT NULL CHECK (group_code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
    name            text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 50),
    description     text CHECK (char_length(description) <= 200),
    is_system       boolean NOT NULL DEFAULT false,
    sort_order      integer NOT NULL DEFAULT 0,
    enabled         boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    updated_by      uuid,
    PRIMARY KEY (tenant_id, group_code)
);
COMMENT ON TABLE common_code_group IS '공통코드 그룹 (학원 설정 > 공통코드)';

CREATE TABLE common_code (
    tenant_id       uuid NOT NULL,
    group_code      text NOT NULL,
    code            text NOT NULL CHECK (char_length(code) BETWEEN 1 AND 30 AND code = btrim(code)),
    name            text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 50),
    sort_order      integer NOT NULL DEFAULT 0,
    enabled         boolean NOT NULL DEFAULT true,
    attr1           text CHECK (char_length(attr1) <= 50),
    attr2           text CHECK (char_length(attr2) <= 50),
    description     text CHECK (char_length(description) <= 200),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    updated_by      uuid,
    PRIMARY KEY (tenant_id, group_code, code),
    FOREIGN KEY (tenant_id, group_code) REFERENCES common_code_group(tenant_id, group_code) ON DELETE CASCADE
);
COMMENT ON TABLE common_code IS '공통코드 (그룹별 코드 값)';
COMMENT ON COLUMN common_code.attr1 IS '보조값 1 (상태 그룹: 색상 tone = good/warning/serious/critical/info/neutral)';
COMMENT ON COLUMN common_code.attr2 IS '보조값 2 (출결 상태: 약칭)';

CREATE TRIGGER trg_common_code_group_updated_at BEFORE UPDATE ON common_code_group
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER trg_common_code_updated_at BEFORE UPDATE ON common_code
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

ALTER TABLE common_code_group ENABLE ROW LEVEL SECURITY;
ALTER TABLE common_code_group FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON common_code_group
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
ALTER TABLE common_code ENABLE ROW LEVEL SECURITY;
ALTER TABLE common_code FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON common_code
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- ---------------------------------------------------------------------
-- 기본 공통코드를 학원에 넣는다. 이미 있는 그룹·코드는 건드리지 않는다 (여러 번 불러도 안전).
-- 학원 생성(AcademyProvisioner)과 이 마이그레이션에서 부른다.
-- 프론트엔드 예시 데이터(frontend/src/api/codes.ts)와 값을 맞춘다.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION seed_common_codes(p_tenant uuid) RETURNS void AS $$
BEGIN
    -- RLS 대상 롤로 불려도 넣을 수 있도록 이 트랜잭션의 학원을 지정한다
    PERFORM set_config('app.tenant_id', p_tenant::text, true);

    INSERT INTO common_code_group (tenant_id, group_code, name, description, is_system, sort_order)
    SELECT p_tenant, g.group_code, g.name, g.description, g.is_system, g.sort_order
      FROM (VALUES
        ('GRADE',             '학년',        '학생·상담·반의 학년',                         false, 10),
        ('STUDENT_STATUS',    '학생 상태',   '재원·휴원·퇴원 (속성1: 색상)',                true,  20),
        ('GENDER',            '성별',        '학생 성별',                                   true,  30),
        ('GUARDIAN_RELATION', '보호자 관계', '학생과 보호자의 관계',                        true,  40),
        ('LEAD_STATUS',       '상담 상태',   '상담·입학 단계 (속성1: 색상)',                true,  50),
        ('LEAD_SOURCE',       '유입 경로',   '상담 문의가 들어온 경로',                     false, 60),
        ('INTEREST_SUBJECT',  '관심 과목',   '상담 문의의 관심 과목',                       false, 70),
        ('TEACHER_SUBJECT',   '담당 과목',   '강사의 담당 과목',                            false, 80),
        ('ATTENDANCE_STATUS', '출결 상태',   '출석·지각·조퇴·결석 (속성1: 색상, 속성2: 약칭)', true, 90),
        ('INVOICE_STATUS',    '청구 상태',   '청구서 납부 상태 (속성1: 색상)',              true,  100),
        ('PAYMENT_METHOD',    '결제 수단',   '수납 결제 수단',                              true,  110)
      ) AS g(group_code, name, description, is_system, sort_order)
    ON CONFLICT (tenant_id, group_code) DO NOTHING;

    INSERT INTO common_code (tenant_id, group_code, code, name, sort_order, attr1, attr2)
    SELECT p_tenant, c.group_code, c.code, c.name, c.sort_order, c.attr1, c.attr2
      FROM (VALUES
        ('GRADE', '초1', '초1', 1, NULL, NULL), ('GRADE', '초2', '초2', 2, NULL, NULL),
        ('GRADE', '초3', '초3', 3, NULL, NULL), ('GRADE', '초4', '초4', 4, NULL, NULL),
        ('GRADE', '초5', '초5', 5, NULL, NULL), ('GRADE', '초6', '초6', 6, NULL, NULL),
        ('GRADE', '중1', '중1', 7, NULL, NULL), ('GRADE', '중2', '중2', 8, NULL, NULL),
        ('GRADE', '중3', '중3', 9, NULL, NULL), ('GRADE', '고1', '고1', 10, NULL, NULL),
        ('GRADE', '고2', '고2', 11, NULL, NULL), ('GRADE', '고3', '고3', 12, NULL, NULL),

        ('STUDENT_STATUS', 'ENROLLED',  '재원', 1, 'good',    NULL),
        ('STUDENT_STATUS', 'PAUSED',    '휴원', 2, 'warning', NULL),
        ('STUDENT_STATUS', 'WITHDRAWN', '퇴원', 3, 'neutral', NULL),

        ('GENDER', 'M', '남', 1, NULL, NULL),
        ('GENDER', 'F', '여', 2, NULL, NULL),

        ('GUARDIAN_RELATION', 'MOTHER',      '어머니', 1, NULL, NULL),
        ('GUARDIAN_RELATION', 'FATHER',      '아버지', 2, NULL, NULL),
        ('GUARDIAN_RELATION', 'GRANDPARENT', '조부모', 3, NULL, NULL),
        ('GUARDIAN_RELATION', 'OTHER',       '기타',   4, NULL, NULL),

        ('LEAD_STATUS', 'NEW',       '신규 문의', 1, 'info',    NULL),
        ('LEAD_STATUS', 'SCHEDULED', '상담 예약', 2, 'warning', NULL),
        ('LEAD_STATUS', 'CONSULTED', '상담 완료', 3, 'serious', NULL),
        ('LEAD_STATUS', 'CONVERTED', '등록 전환', 4, 'good',    NULL),
        ('LEAD_STATUS', 'LOST',      '미등록',    5, 'neutral', NULL),

        ('LEAD_SOURCE', '지인 소개',       '지인 소개',       1, NULL, NULL),
        ('LEAD_SOURCE', '네이버 블로그',   '네이버 블로그',   2, NULL, NULL),
        ('LEAD_SOURCE', '맘카페',          '맘카페',          3, NULL, NULL),
        ('LEAD_SOURCE', '인스타그램',      '인스타그램',      4, NULL, NULL),
        ('LEAD_SOURCE', '전단지',          '전단지',          5, NULL, NULL),
        ('LEAD_SOURCE', '재원생 형제',     '재원생 형제',     6, NULL, NULL),
        ('LEAD_SOURCE', '네이버 플레이스', '네이버 플레이스', 7, NULL, NULL),

        ('INTEREST_SUBJECT', '수학',      '수학',      1, NULL, NULL),
        ('INTEREST_SUBJECT', '영어',      '영어',      2, NULL, NULL),
        ('INTEREST_SUBJECT', '수학+영어', '수학+영어', 3, NULL, NULL),
        ('INTEREST_SUBJECT', '국어',      '국어',      4, NULL, NULL),
        ('INTEREST_SUBJECT', '과학',      '과학',      5, NULL, NULL),

        ('TEACHER_SUBJECT', '수학', '수학', 1, NULL, NULL),
        ('TEACHER_SUBJECT', '영어', '영어', 2, NULL, NULL),
        ('TEACHER_SUBJECT', '국어', '국어', 3, NULL, NULL),
        ('TEACHER_SUBJECT', '과학', '과학', 4, NULL, NULL),

        ('ATTENDANCE_STATUS', 'PRESENT',     '출석',     1, 'good',     '출'),
        ('ATTENDANCE_STATUS', 'LATE',        '지각',     2, 'warning',  '지'),
        ('ATTENDANCE_STATUS', 'EARLY_LEAVE', '조퇴',     3, 'serious',  '조'),
        ('ATTENDANCE_STATUS', 'ABSENT',      '결석',     4, 'critical', '결'),
        ('ATTENDANCE_STATUS', 'EXCUSED',     '사유결석', 5, 'info',     '사'),

        ('INVOICE_STATUS', 'PAID',               '완납',     1, 'good',     NULL),
        ('INVOICE_STATUS', 'PARTIAL',            '부분납',   2, 'warning',  NULL),
        ('INVOICE_STATUS', 'UNPAID',             '미납',     3, 'critical', NULL),
        ('INVOICE_STATUS', 'CANCELED',           '취소',     4, 'neutral',  NULL),
        ('INVOICE_STATUS', 'REFUNDED',           '환불',     5, 'neutral',  NULL),
        ('INVOICE_STATUS', 'PARTIALLY_REFUNDED', '부분환불', 6, 'neutral',  NULL),

        ('PAYMENT_METHOD', 'CARD',            '카드',     1, NULL, NULL),
        ('PAYMENT_METHOD', 'EASY_PAY',        '간편결제', 2, NULL, NULL),
        ('PAYMENT_METHOD', 'VIRTUAL_ACCOUNT', '가상계좌', 3, NULL, NULL),
        ('PAYMENT_METHOD', 'TRANSFER',        '계좌이체', 4, NULL, NULL),
        ('PAYMENT_METHOD', 'CASH',            '현금',     5, NULL, NULL)
      ) AS c(group_code, code, name, sort_order, attr1, attr2)
    ON CONFLICT (tenant_id, group_code, code) DO NOTHING;
END;
$$ LANGUAGE plpgsql;
COMMENT ON FUNCTION seed_common_codes(uuid) IS '학원에 기본 공통코드를 넣는다 (이미 있으면 건너뜀)';

-- 기존 학원에 기본 공통코드를 넣는다
DO $$
DECLARE
    t uuid;
BEGIN
    FOR t IN SELECT id FROM tenant LOOP
        PERFORM seed_common_codes(t);
    END LOOP;
    PERFORM set_config('app.tenant_id', '', true);
END $$;
