# 데이터 모델 (Data Model)

> 프로젝트: 학원관리 SaaS (구독형)
> 문서 버전: v0.1 (초안) · 작성일: 2026-10-13
> DDL: [02_ddl-draft.sql](./02_ddl-draft.sql) (설계 검토용) → 구현 기준: [V1__init.sql](../../05_src/src/main/resources/db/migration/V1__init.sql)
> 근거: [요구사항 명세](../../01_specs/02_requirements.md) · [미결 사항](../../02_clarifications/01_open-issues.md)

> ⚠️ 이 모델은 미결 사항(CL-001~012)의 **권고안을 가정**하고 작성했습니다. 결정이 바뀌면 함께 고칩니다.

## 1. 설계 규칙

| 항목 | 규칙 | 근거 |
|---|---|---|
| 명명 | 테이블·컬럼 모두 `snake_case`, 테이블명은 단수형 | |
| 기본키 | `id uuid DEFAULT uuidv7()` | CL-010 |
| 테넌트 키 | 학원 데이터는 모두 `tenant_id uuid NOT NULL` | NFR-TEN-001 |
| 테넌트 간 참조 차단 | 자식 테이블의 FK는 `(tenant_id, 부모_id)` 복합 FK로 걸어 **다른 학원 행을 참조할 수 없게** 함 | NFR-TEN-002 |
| 격리 | `tenant_id` 테이블에 RLS 정책 `tenant_isolation` + `FORCE ROW LEVEL SECURITY` | CL-011 |
| 코드값 | `text` + `CHECK` 제약 (ENUM 타입은 값 추가·삭제가 번거로워 쓰지 않음) | |
| 금액 | `bigint`, 원 단위 | |
| 시각 | `timestamptz`(UTC 저장, 화면에서 Asia/Seoul로 표시), 날짜는 `date` | NFR-USA-004 |
| 개인정보 | `*_enc bytea`(AES-256-GCM), `*_hash text`(HMAC 검색용), `phone_last4` | CL-012 |
| 감사 컬럼 | `created_at`, `updated_at`(트리거로 자동 갱신) | |
| 삭제 | 업무 데이터는 물리 삭제 대신 상태값(`status`)으로 관리. 해지 후 파기는 배치로 처리 | FR-AC-105 |

## 2. 영역 구성

| 영역 | 테이블 | 관련 모듈 |
|---|---|---|
| 플랫폼·계정 | `user_account`, `platform_operator`, `terms`, `terms_agreement` | auth, platform |
| 테넌트 | `tenant`, `tenant_status_history`, `branch`, `tenant_pg_account` | tenant |
| 권한 | `tenant_role`, `tenant_role_permission`, `tenant_member`, `tenant_member_branch`, `invitation` | auth, staff |
| 구독·빌링 | `plan`, `plan_feature`, `subscription`, `subscription_invoice`, `subscription_payment`, `coupon`, `coupon_redemption`, `message_point_ledger` | subscription |
| 고객지원 | `platform_notice`, `support_ticket`, `support_ticket_message`, `faq` | platform |
| 학생·상담 | `student`, `student_status_history`, `guardian`, `student_guardian`, `consultation_lead`, `consultation_note`, `consultation_request` | student, consultation |
| 수업 | `subject`, `course`, `classroom`, `class_group`, `class_schedule`, `lesson`, `enrollment` | course |
| 출결 | `attendance`, `checkin_log` | attendance |
| 학습 | `assignment`, `assignment_submission`, `exam`, `exam_score`, `learning_report` | learning |
| 수납 | `student_tuition`, `student_tuition_history`, `discount_policy`, `student_discount`, `invoice`, `invoice_item`, `tuition_payment`, `refund` | billing |
| 커뮤니케이션 | `message_template`, `message_send`, `message_recipient`, `notification_rule`, `notice`, `notice_target` | messaging |
| 공통 인프라 | `audit_log`(월 파티션), `outbox_event` | 공통 |

총 **60개 테이블**(파티션 제외).

---

## 3. ERD

### 3.1 플랫폼·테넌트·구독

```mermaid
erDiagram
    user_account ||--o| platform_operator : "운영자"
    user_account ||--o{ terms_agreement : agrees
    terms ||--o{ terms_agreement : ""
    user_account ||--o{ tenant : "owner"
    tenant ||--o{ branch : has
    tenant ||--o{ tenant_member : has
    user_account ||--o{ tenant_member : "소속"
    tenant_role ||--o{ tenant_member : ""
    tenant_role ||--o{ tenant_role_permission : ""
    tenant_member ||--o{ tenant_member_branch : ""
    branch ||--o{ tenant_member_branch : ""
    tenant ||--o{ invitation : ""
    tenant ||--o{ tenant_pg_account : "수강료 PG"

    plan ||--o{ plan_feature : ""
    plan ||--o{ subscription : ""
    tenant ||--o{ subscription : ""
    subscription ||--o{ subscription_invoice : ""
    subscription_invoice ||--o{ subscription_payment : "재시도"
    coupon ||--o{ coupon_redemption : ""
    coupon |o--o{ subscription : ""
    tenant ||--o{ message_point_ledger : "포인트"
```

### 3.2 학생·수업·출결·학습

```mermaid
erDiagram
    branch ||--o{ student : ""
    student ||--o{ student_guardian : ""
    guardian ||--o{ student_guardian : ""
    student ||--o{ student_status_history : ""
    consultation_lead |o--o| student : "전환"
    consultation_lead ||--o{ consultation_note : ""
    student ||--o{ consultation_note : ""

    subject ||--o{ course : ""
    course ||--o{ class_group : ""
    tenant_member |o--o{ class_group : "담당 강사"
    class_group ||--o{ class_schedule : "주간 규칙"
    class_group ||--o{ lesson : "회차"
    classroom |o--o{ lesson : ""
    student ||--o{ enrollment : ""
    class_group ||--o{ enrollment : ""

    lesson ||--o{ attendance : ""
    student ||--o{ attendance : ""
    student ||--o{ checkin_log : "등하원"

    class_group ||--o{ assignment : ""
    assignment ||--o{ assignment_submission : ""
    class_group ||--o{ exam : ""
    exam ||--o{ exam_score : ""
    student ||--o{ learning_report : ""
```

### 3.3 수납·커뮤니케이션

```mermaid
erDiagram
    student ||--o{ student_tuition : ""
    class_group |o--o{ student_tuition : ""
    student ||--o{ invoice : ""
    invoice ||--|{ invoice_item : ""
    student_tuition |o--o{ invoice_item : ""
    class_group |o--o{ invoice_item : ""
    invoice ||--o{ tuition_payment : ""
    tuition_payment ||--o{ refund : ""
    discount_policy ||--o{ student_discount : ""
    student ||--o{ student_discount : ""

    message_template |o--o{ message_send : ""
    message_send ||--o{ message_recipient : ""
    guardian |o--o{ message_recipient : ""
    message_template |o--o{ notification_rule : ""
    notice ||--o{ notice_target : ""
    class_group ||--o{ notice_target : ""
```

---

## 4. 핵심 설계 결정

### 4.1 사용자·학원 소속 구조

```
user_account (전역 1개)
   └─ tenant_member (학원별 소속, 역할 1개)
         ├─ 원장/직원/강사 → 업무 권한
         └─ 학부모/학생   → guardian.user_id / student.user_id 로 데이터 연결
```

- 한 사람이 A학원 강사이면서 B학원 학부모일 수 있습니다(FR-CM-007).
- **학생·보호자는 계정 없이도 존재**합니다. 학원이 등록한 `student`, `guardian`은 관리 대상이고, 포털에 가입하면 `user_id`가 연결됩니다(CL-006).
- 형제·자매는 같은 `guardian`에 연결된 학생들로 판단합니다(FR-AC-015).

### 4.2 수업 → 회차 → 출결

- `class_schedule`: "매주 월·수 19:00~21:00" 같은 **반복 규칙**
- `lesson`: 규칙에서 생성한 **실제 수업 회차**(배치로 4주치를 미리 생성). 휴강·보강은 회차 단위로 처리합니다.
- `attendance`: 회차 × 학생. 출결 통계는 이 테이블을 기준으로 집계합니다.
- 강사·강의실 시간 충돌은 요구사항상 **경고**이므로 제약 조건 대신 GiST 인덱스로 겹침을 조회합니다(FR-AC-033).
- 같은 학생을 같은 반에 기간이 겹치게 배정하는 것은 `EXCLUDE` 제약으로 **차단**합니다(FR-AC-032).

### 4.3 수납

- **수강료의 기준은 학생이다** (`student_tuition`, V4). 학생마다 항목별 월 금액·개별 할인·청구 기간(`start_month`~`end_month`)을 둡니다. 반 배정 시 `class_group.tuition_amount`(반 기본 수강료)로 한 줄이 만들어지며, 이후 학생별로 바꿀 수 있습니다. 반과 무관한 항목(특강·교재비)은 `class_group_id`를 비웁니다.
- 같은 학생의 같은 반 수강료는 기간이 겹치지 않도록 `ex_student_tuition_class_period` 제약으로 막습니다. 개별 할인은 수강료를 넘을 수 없고(CHECK), 휴원·퇴원 시 그 달까지만 청구하도록 `end_month`를 채웁니다.
- 학생 수강료의 등록·수정·청구 종료·삭제는 `student_tuition_history`(V6)에 변경 후 상태로 남깁니다. 삭제된 항목의 이력도 남도록 `student_tuition`에는 FK를 걸지 않고 `student_id`로 묶습니다.
- 학생 삭제는 잘못 등록한 경우만 허용합니다. 학생 소유 데이터(반 배정·수강료·보호자 연결)는 함께 지우고, 청구·출결·상담 등 기록이 있으면 거부합니다(퇴원 처리 안내). 다른 학생과 연결되지 않은 보호자 개인정보도 함께 지웁니다.
- 월 일괄 청구 금액 = 청구 월에 유효한 `student_tuition`(금액 − 개별 할인) + 자동 할인 정책. 청구서 항목은 `invoice_item.student_tuition_id`로 출처를 남깁니다.
- 월 일괄 청구는 `(tenant_id, student_id, billing_month)` 부분 유니크 인덱스로 **재실행해도 중복 청구가 생기지 않게** 합니다(멱등성).
- 청구 시점의 금액·할인은 `invoice_item`에 **스냅샷**으로 저장합니다. 이후 수강료를 바꿔도 과거 청구서는 바뀌지 않습니다.
- 금액 정합성은 CHECK 제약으로 보장합니다: `total = gross - discount`, `amount = qty × unit_price - discount`.
- 환불은 학원법 기준 **계산값**(`calculated_amount`, `calc_detail`)과 **직원 확정값**(`approved_amount`)을 나눠 기록합니다(FR-AC-065).

### 4.4 구독 상태 흐름

```mermaid
stateDiagram-v2
    [*] --> TRIAL : 학원 개설
    TRIAL --> ACTIVE : 요금제 결제
    TRIAL --> CANCELED : 체험 종료 후 미결제
    ACTIVE --> PAST_DUE : 정기결제 실패 (1·3·7일 재시도)
    PAST_DUE --> ACTIVE : 재시도 성공 / 결제수단 변경
    PAST_DUE --> SUSPENDED : 최종 실패 + 7일
    SUSPENDED --> ACTIVE : 결제 완료
    SUSPENDED --> CANCELED : 해지
    ACTIVE --> CANCELED : 해지 (기간 만료 시)
    CANCELED --> [*] : 30일 후 데이터 파기
```

- `tenant.status`와 `subscription.status`는 같은 값 체계를 씁니다. 원본은 `subscription`이고, `tenant.status`는 빠른 접근 제어 판단용 비정규화 값입니다(두 값은 같은 트랜잭션에서 갱신).
- `SUSPENDED` 상태에서는 조회만 가능합니다(FR-PA-014).

### 4.5 메시지 포인트

- 잔액을 컬럼 하나로 갱신하지 않고 **원장(ledger)** 방식으로 기록합니다. 잔액은 최신 행의 `balance_after`입니다.
- 발송 요청 시 예상 포인트를 `points_reserved`로 잡고, 결과를 받으면 `points_used`로 확정한 뒤 차액을 환원합니다(FR-AC-071).
- 동시 발송 시 잔액이 꼬이지 않도록 원장 기록은 테넌트 단위 advisory lock으로 직렬화합니다.

---

## 5. 테넌트 격리 (RLS) 운영 방식

```sql
-- 애플리케이션: 트랜잭션 시작 직후
SET LOCAL app.tenant_id = '0192f3a1-...';

-- 모든 tenant_id 테이블에 적용된 정책
CREATE POLICY tenant_isolation ON student
  USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
  WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
```

| DB 롤 | 용도 | RLS |
|---|---|---|
| 마이그레이션 계정 (테이블 소유자) | Flyway | 적용됨(FORCE). 시드 데이터 입력 시 `app.tenant_id` 설정 필요 |
| `sigma_app` | 학원 백오피스·포털 API | **적용** |
| `sigma_platform` | 운영 콘솔, 배치(일괄 청구·정기결제), 로그인 시 소속 학원 목록 조회 | `BYPASSRLS` |

- `app.tenant_id`를 설정하지 않으면 **아무 행도 보이지 않습니다**(안전한 기본값).
- RLS 제외: `tenant`(로그인·플랫폼 흐름), `audit_log`, `outbox_event`(tenant_id NULL 허용, INSERT 위주).
- 테넌트 격리 테스트(NFR-TEN-003)는 Testcontainers로 두 학원 데이터를 만들고, A학원 컨텍스트에서 B학원 데이터가 0건인지 모든 테넌트 테이블에 대해 검증합니다.

---

## 6. 인덱스·성능 고려

| 대상 | 인덱스 | 용도 |
|---|---|---|
| `student` | `(tenant_id, branch_id, status)`, `(tenant_id, name)`, `phone_hash`, `phone_last4` | 학생 목록 필터, 이름·연락처 검색 |
| `invoice` | 부분 인덱스 `status IN ('UNPAID','PARTIAL')` | 미납 목록, 독촉 배치 |
| `lesson` | GiST `(classroom_id, tstzrange)`, `(teacher_member_id, tstzrange)` | 시간표 충돌 검사 |
| `subscription_invoice` | 부분 인덱스 `status = 'FAILED'` on `next_retry_at` | 결제 재시도 배치 |
| `message_send` | 부분 인덱스 `status = 'QUEUED'` | 예약 발송 큐 |
| `outbox_event` | 부분 인덱스 `published_at IS NULL` | 이벤트 발행 |
| `audit_log` | 월별 RANGE 파티션 | 2년 보관 후 파티션 단위 삭제 |

- RLS 조건이 모든 쿼리에 붙으므로 주요 인덱스는 `tenant_id`로 시작하게 만들었습니다.
- 통계(FR-AC-090~092)는 처음에는 원본 테이블에서 바로 집계하고, 느려지면 일 단위 집계 테이블이나 materialized view를 추가합니다.

## 7. 검증 결과 (2026-10-13, PostgreSQL 18.6 Docker)

스크립트: [06_tests/02_integration/01_ddl-verify.sql](../../06_tests/02_integration/01_ddl-verify.sql)

| # | 검증 항목 | 기대 | 결과 |
|---|---|---|---|
| - | DDL 전체 적용 | 오류 없음 | ✅ 테이블 60, RLS 48, updated_at 트리거 40 |
| T1 | 다른 학원 지점에 학생 등록 (복합 FK) | 거부 | ✅ FK 위반 |
| T2 | 테넌트 컨텍스트 없이 조회 | 0건 | ✅ 0건 |
| T3 | A학원 컨텍스트에서 조회 | A학원 2건, B학원 0건 | ✅ |
| T4 | A학원 컨텍스트에서 B학원 행 INSERT | 거부 | ✅ RLS 정책 위반 |
| T5 | A학원 컨텍스트에서 B학원 행 UPDATE | 0건 | ✅ UPDATE 0 |
| T6 | 커밋 후 컨텍스트 잔존 여부 (`SET LOCAL`) | 0건 | ✅ |
| T7 | 같은 반 기간 중복 수강 배정 | 거부 | ✅ EXCLUDE 위반 |
| T8 | 같은 학생·같은 월 일괄 청구 중복 | 거부 | ✅ 유니크 위반 |
| T9 | 청구 금액 불일치 (`total ≠ gross - discount`) | 거부 | ✅ CHECK 위반 |
| T10 | `updated_at` 자동 갱신 | 갱신됨 | ✅ |
| T11 | 앱 롤의 감사 로그 수정 | 거부 | ✅ 권한 없음 |
| T12 | `uuidv7()` 시간순 생성 | 순서 보장 | ✅ |

RLS 미적용 테넌트 테이블은 의도한 대로 `audit_log`(파티션 포함)와 `outbox_event`뿐입니다.

**구현 단계 보강 (2026-10-13)**: 테넌트 테이블끼리의 FK를 전부 `(tenant_id, id)` 복합 FK로 바꿨습니다(`tenant_role_permission`, `tenant_member`, `tenant_member_branch`, `invitation`, `subscription_invoice`, `subscription_payment`, `support_ticket_message`). 수강 기간 중복 제약은 `ex_enrollment_period`로 이름을 붙였고, 이후 테이블에도 앱 롤 권한이 자동 부여되도록 `ALTER DEFAULT PRIVILEGES`를 추가했습니다. 이 규칙은 `TenantIsolationIT`가 매 빌드마다 검사합니다.

## 8. 남은 작업

- [ ] **외부 연동 설정 (FR-PA-026)**: `integration_setting(type, key, value_enc bytea, updated_by, updated_at)` (플랫폼 단위, RLS 없음, `sigma_platform`만 접근)과 `tenant_messaging_channel(tenant_id, channel_id, sender_key_enc, status, use_shared_channel)` (테넌트 테이블, RLS 적용)을 V2로 추가. 서버 기동 시 환경 변수가 있으면 DB 값보다 우선 적용
- [ ] **소셜 로그인 확장 (FR-CM-003, 2026-10-13 결정)**: `user_account.kakao_id` 컬럼 대신 `user_social_account(user_id, provider, provider_user_id, email, linked_at)` 테이블을 V2 마이그레이션으로 추가하고 `UNIQUE(provider, provider_user_id)`를 건다 (카카오·네이버·구글, 계정당 여러 개 연결)

- [x] DDL을 PostgreSQL 18에서 실행 검증
- [ ] 권한 코드(`permission_code`) 목록 정의 → `03_design/03_contracts`
- [ ] 기본 역할(OWNER/MANAGER/STAFF/TEACHER/GUARDIAN/STUDENT)과 요금제 시드 데이터
- [ ] 학원법 환불 계산 규칙 상세화 (`calc_detail` 스키마)
- [ ] 해지 테넌트 데이터 파기 절차 (테이블별 삭제 순서)
