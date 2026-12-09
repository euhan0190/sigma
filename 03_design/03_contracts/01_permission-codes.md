# 권한 코드 정의 (Permission Codes)

> 프로젝트: 학원관리 SaaS (구독형)
> 문서 버전: v0.1 (초안) · 작성일: 2026-10-13
> 관련: [메뉴 구성](../../01_specs/01_menu-structure.md) · [요구사항](../../01_specs/02_requirements.md) · [데이터 모델](../02_data-model/01_data-model.md)

## 1. 권한 모델

권한 판정은 아래 **4단계를 모두 통과**해야 허용됩니다.

| 단계 | 확인 내용 | 저장 위치 | 실패 시 |
|---|---|---|---|
| ① 테넌트 상태 | 학원이 `SUSPENDED`이면 읽기만 허용, `CANCELED`이면 데이터 내보내기만 허용 | `tenant.status` | `403 TENANT_SUSPENDED` |
| ② 요금제 기능 | 해당 기능이 요금제에 포함되는지 | `plan_feature` | `403 FEATURE_NOT_IN_PLAN` |
| ③ 역할 권한 | 역할에 권한 코드가 있는지 | `tenant_role_permission` | `403 PERMISSION_DENIED` |
| ④ 데이터 범위 | 역할의 `data_scope`에 맞는 데이터인지 | `tenant_role.data_scope` | `404 NOT_FOUND` (존재 여부를 노출하지 않음) |

- 테넌트 격리(다른 학원 데이터 차단)는 이 4단계와 별개로 **DB RLS가 항상 적용**됩니다.
- Spring Security에서 ①~③은 `@PreAuthorize("hasPermission('STUDENT_WRITE')")` 형태로, ④는 조회 쿼리의 조건(Specification)으로 구현합니다.

### 1.1 데이터 범위 (`data_scope`)

| 값 | 의미 | 예 |
|---|---|---|
| `ALL` | 학원 전체 (모든 지점) | 원장 |
| `BRANCH` | 배정된 지점(`tenant_member_branch`)의 데이터 | 지점 실장 |
| `ASSIGNED` | 본인이 담당하는 반과 그 반의 학생 | 강사 |
| `SELF` | 본인 또는 연결된 자녀 | 학부모, 학생 |

## 2. 학원 권한 코드

명명 규칙: `{리소스}_{동작}` · 동작은 `READ`(조회), `WRITE`(등록·수정·삭제), 그 밖의 특수 동작

| 권한 코드 | 설명 | 메뉴 | 요금제 기능 |
|---|---|---|---|
| `DASHBOARD_READ` | 대시보드 조회 | M-AC-01 | - |
| `STUDENT_READ` | 학생 목록·상세 조회 (개인정보 마스킹) | M-AC-02 | - |
| `STUDENT_WRITE` | 학생 등록·수정·휴퇴원, 엑셀 일괄 등록 | M-AC-02 | `STUDENT_LIMIT` |
| `STUDENT_PII_READ` | 연락처·생년월일 마스킹 해제 조회 (감사 로그 기록) | M-AC-02 | - |
| `STUDENT_EXPORT` | 학생 목록 엑셀 다운로드 (감사 로그 기록) | M-AC-02 | - |
| `CONSULT_READ` | 상담 문의·기록 조회 | M-AC-03 | `CONSULTATION` |
| `CONSULT_WRITE` | 상담 문의·기록 등록, 입학 전환 | M-AC-03 | `CONSULTATION` |
| `CLASS_READ` | 과목·과정·반·시간표·강의실 조회 | M-AC-04 | - |
| `CLASS_WRITE` | 과목·과정·반·시간표·강의실 관리, 학생 반 배정 | M-AC-04 | - |
| `LESSON_WRITE` | 휴강·보강 등록 | M-AC-04 | - |
| `ATTENDANCE_READ` | 출결 조회·통계 | M-AC-05 | - |
| `ATTENDANCE_WRITE` | 출결 입력·수정 | M-AC-05 | - |
| `CHECKIN_OPERATE` | 등하원 키오스크 운영 (태블릿 전용 계정) | M-AC-05 | `CHECKIN` |
| `LEARNING_READ` | 과제·시험·성적·리포트 조회 | M-AC-06 | `LEARNING` |
| `LEARNING_WRITE` | 과제·시험·성적 입력, 리포트 작성·발송 | M-AC-06 | `LEARNING` |
| `BILLING_READ` | 수강료 설정·청구서·수납 내역·미납 조회 | M-AC-07 | - |
| `BILLING_WRITE` | 수강료·할인 설정, 청구서 발행·취소, 독촉 발송 | M-AC-07 | - |
| `PAYMENT_WRITE` | 오프라인 수납 등록, 결제 취소 | M-AC-07 | - |
| `REFUND_APPROVE` | 환불 금액 확정·처리 | M-AC-07 | - |
| `MESSAGE_READ` | 발송 이력·포인트 잔액 조회 | M-AC-08 | - |
| `MESSAGE_SEND` | 문자·알림톡 발송, 템플릿 관리 | M-AC-08 | - |
| `NOTICE_WRITE` | 포털 공지 작성 | M-AC-08 | - |
| `STAFF_READ` | 직원 목록 조회 | M-AC-09 | - |
| `STAFF_WRITE` | 직원 초대·비활성화 | M-AC-09 | `STAFF_LIMIT` |
| `ROLE_WRITE` | 역할·권한 설정 | M-AC-09 | - |
| `PAYROLL_READ` | 강의 시수·급여 기초자료 조회 | M-AC-09 | `PAYROLL` |
| `REPORT_SALES` | 매출 통계 조회 | M-AC-10 | - |
| `REPORT_OPERATION` | 학생·운영 통계 조회 | M-AC-10 | - |
| `SETTINGS_WRITE` | 학원 정보·알림 규칙 설정 | M-AC-11 | - |
| `BRANCH_WRITE` | 지점 추가·수정 | M-AC-11 | `MULTI_BRANCH` |
| `SUBSCRIPTION_MANAGE` | 요금제 변경, 결제수단, 해지 | M-AC-11 | - |
| `DATA_EXPORT` | 학원 전체 데이터 내보내기 (감사 로그 기록) | M-AC-11 | - |

### 2.1 포털 권한 코드

| 권한 코드 | 설명 | 메뉴 |
|---|---|---|
| `PORTAL_READ` | 시간표·출결·학습·공지 조회 (`SELF` 범위) | M-PT-01~04, 06 |
| `PORTAL_PAY` | 청구서 결제, 영수증 다운로드 | M-PT-05 |
| `PORTAL_REQUEST` | 상담 신청 | M-PT-06 |

## 3. 기본 역할과 권한 매트릭스

학원을 개설하면 아래 6개 시스템 역할(`is_system = true`)이 자동으로 만들어집니다. 원장은 시스템 역할을 복사해 사용자 정의 역할을 만들 수 있습니다(FR-AC-081).

| 권한 코드 | OWNER 원장 | MANAGER 실장 | STAFF 행정 | TEACHER 강사 | GUARDIAN 학부모 | STUDENT 학생 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| **data_scope** | ALL | ALL | BRANCH | ASSIGNED | SELF | SELF |
| DASHBOARD_READ | ● | ● | ● | ● | | |
| STUDENT_READ | ● | ● | ● | ● | | |
| STUDENT_WRITE | ● | ● | ● | | | |
| STUDENT_PII_READ | ● | ● | ● | | | |
| STUDENT_EXPORT | ● | ● | | | | |
| CONSULT_READ | ● | ● | ● | ● | | |
| CONSULT_WRITE | ● | ● | ● | ● | | |
| CLASS_READ | ● | ● | ● | ● | | |
| CLASS_WRITE | ● | ● | ● | | | |
| LESSON_WRITE | ● | ● | ● | ● | | |
| ATTENDANCE_READ | ● | ● | ● | ● | | |
| ATTENDANCE_WRITE | ● | ● | ● | ● | | |
| LEARNING_READ | ● | ● | | ● | | |
| LEARNING_WRITE | ● | ● | | ● | | |
| BILLING_READ | ● | ● | ● | | | |
| BILLING_WRITE | ● | ● | ● | | | |
| PAYMENT_WRITE | ● | ● | ● | | | |
| REFUND_APPROVE | ● | ● | | | | |
| MESSAGE_READ | ● | ● | ● | ● | | |
| MESSAGE_SEND | ● | ● | ● | ● | | |
| NOTICE_WRITE | ● | ● | ● | | | |
| STAFF_READ | ● | ● | | | | |
| STAFF_WRITE | ● | | | | | |
| ROLE_WRITE | ● | | | | | |
| PAYROLL_READ | ● | | | | | |
| REPORT_SALES | ● | ● | | | | |
| REPORT_OPERATION | ● | ● | ● | | | |
| SETTINGS_WRITE | ● | ● | | | | |
| BRANCH_WRITE | ● | | | | | |
| SUBSCRIPTION_MANAGE | ● | | | | | |
| DATA_EXPORT | ● | | | | | |
| PORTAL_READ | | | | | ● | ● |
| PORTAL_PAY | | | | | ● | |
| PORTAL_REQUEST | | | | | ● | ● |

- 강사(`ASSIGNED`)의 `MESSAGE_SEND`는 담당 반 학부모에게만 발송할 수 있습니다.
- 등하원 키오스크는 별도 역할 `KIOSK`(권한 `CHECKIN_OPERATE`만 보유, `BRANCH` 범위)로 태블릿 전용 계정을 발급합니다.
- **OWNER 역할은 학원당 1명**이며 변경할 수 없습니다. 원장 위임은 별도 절차(본인 인증)로 처리합니다.

## 4. 플랫폼 운영자 권한

`platform_operator.role` 기준으로 판정합니다. 운영자 API는 `sigma_platform` DB 롤(RLS 우회)을 사용하므로, 권한 범위를 좁게 유지합니다.

| 기능 | SUPER_ADMIN | OPERATOR | CS | FINANCE |
|---|:-:|:-:|:-:|:-:|
| 대시보드 조회 | ● | ● | ● | ● |
| 학원 조회 | ● | ● | ● | ● |
| 학원 상태 변경 | ● | ● | | |
| 대리 접속 (학원 동의 필요) | ● | | ● | |
| 요금제·쿠폰 관리 | ● | ● | | |
| 결제 내역 조회 | ● | ● | | ● |
| 환불·세금계산서 처리 | ● | | | ● |
| 메시지 포인트 충전·조정 | ● | | | ● |
| 공지·FAQ 관리 | ● | ● | ● | |
| 1:1 문의 답변 | ● | ● | ● | |
| 운영자 계정 관리 | ● | | | |
| 감사 로그 조회 | ● | | | |
| 약관 관리 | ● | ● | | |

- 운영자는 2단계 인증이 필수입니다(FR-CM-004).
- 대리 접속 중에는 운영자에게 해당 학원 OWNER 권한을 주되, `SUBSCRIPTION_MANAGE`, `ROLE_WRITE`, `DATA_EXPORT`는 막습니다. 모든 요청은 `audit_log.impersonator_id`에 기록됩니다.

## 5. 감사 로그 대상 동작

| `audit_log.action` | 발생 시점 |
|---|---|
| `LOGIN_SUCCESS` / `LOGIN_FAILURE` | 로그인 |
| `PII_VIEW` | `STUDENT_PII_READ`로 마스킹 해제 조회 |
| `PII_EXPORT` | 학생 엑셀 다운로드, 전체 데이터 내보내기 |
| `ROLE_CHANGE` | 역할·권한 변경, 직원 역할 변경 |
| `MEMBER_INVITE` / `MEMBER_DISABLE` | 직원 초대·비활성화 |
| `PAYMENT_CANCEL` / `REFUND_APPROVE` | 결제 취소, 환불 확정 |
| `SUBSCRIPTION_CHANGE` | 요금제 변경·해지 |
| `TENANT_STATUS_CHANGE` | 운영자의 학원 상태 변경 |
| `IMPERSONATION_START` / `IMPERSONATION_END` | 대리 접속 |
