-- =====================================================================
-- V3: 기초 데이터 — 요금제(CL-003 권고안)와 약관 초안
-- 요금제 가격·한도는 운영 콘솔(요금제 관리)에서 바꿀 수 있다.
-- 약관 본문은 법무 검토 후 새 버전으로 등록한다 (FR-PA-025).
-- =====================================================================

INSERT INTO plan (code, name, monthly_price, yearly_price, sort_order) VALUES
    ('BASIC',    'Basic',     49000,  490000, 1),
    ('STANDARD', 'Standard',  99000,  990000, 2),
    ('PREMIUM',  'Premium',  199000, 1990000, 3);

INSERT INTO plan_feature (plan_id, feature_code, enabled, limit_value)
SELECT p.id, f.code, f.enabled, f.limit_value
  FROM plan p
  JOIN (VALUES
    ('BASIC',    'STUDENT_LIMIT', true,   50), ('BASIC',    'STAFF_LIMIT', true,    2),
    ('BASIC',    'CONSULTATION',  false, NULL), ('BASIC',    'LEARNING',    false, NULL),
    ('BASIC',    'CHECKIN',       false, NULL), ('BASIC',    'PAYROLL',     false, NULL),
    ('BASIC',    'MULTI_BRANCH',  false, NULL),
    ('STANDARD', 'STUDENT_LIMIT', true,  200), ('STANDARD', 'STAFF_LIMIT', true,   10),
    ('STANDARD', 'CONSULTATION',  true,  NULL), ('STANDARD', 'LEARNING',    true,  NULL),
    ('STANDARD', 'CHECKIN',       true,  NULL), ('STANDARD', 'PAYROLL',     false, NULL),
    ('STANDARD', 'MULTI_BRANCH',  false, NULL),
    ('PREMIUM',  'STUDENT_LIMIT', true,  NULL), ('PREMIUM',  'STAFF_LIMIT', true,  NULL),
    ('PREMIUM',  'CONSULTATION',  true,  NULL), ('PREMIUM',  'LEARNING',    true,  NULL),
    ('PREMIUM',  'CHECKIN',       true,  NULL), ('PREMIUM',  'PAYROLL',     true,  NULL),
    ('PREMIUM',  'MULTI_BRANCH',  true,     5)
  ) AS f(plan_code, code, enabled, limit_value) ON f.plan_code = p.code;

INSERT INTO terms (type, version, content, required, effective_at) VALUES
    ('SERVICE',   '0.1', '[초안] Sigma 학원관리 서비스 이용약관 — 법무 검토 후 정식 버전으로 교체해야 합니다.', true,  now()),
    ('PRIVACY',   '0.1', '[초안] 개인정보 수집·이용 동의 — 수집 항목: 이름, 아이디, 이메일, 휴대폰 번호 / 목적: 회원 관리, 서비스 제공 / 보유 기간: 탈퇴 시까지. 법무 검토 후 교체해야 합니다.', true,  now()),
    ('MARKETING', '0.1', '[초안] 혜택·이벤트 정보 수신 동의 (선택)', false, now());
