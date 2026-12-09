# API 목록 (API Catalog)

> 프로젝트: 학원관리 SaaS (구독형)
> 문서 버전: v0.1 (초안) · 작성일: 2026-10-13
> 규약: [02_api-conventions.md](./02_api-conventions.md) · 상세 명세(MVP): [04_openapi.yaml](./04_openapi.yaml)

- 경로는 `/api/v1` 뒤의 부분만 적습니다.
- **명세** 열: ✅ = OpenAPI에 상세 정의됨(P1 MVP 핵심), 빈칸 = 목록만 정의(구현 시 OpenAPI에 추가)
- **권한** 열의 코드는 [권한 코드](./01_permission-codes.md) 참조

## 1. 인증·계정 (`auth`, `public`)

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| POST | `/public/signup/verification` | 가입 인증번호 발송 (이메일/휴대폰) | 공개 | FR-CM-001 | P1 | ✅ |
| POST | `/public/signup` | 원장 가입 + 학원 개설 + 체험 시작 | 공개 | FR-CM-001, 008 | P1 | ✅ |
| POST | `/auth/login` | 로그인 → 소속 학원 목록 | 공개 | FR-CM-002 | P1 | ✅ |
| POST | `/auth/login/mfa` | 2단계 인증 코드 확인 | 임시 토큰 | FR-CM-004 | P1 | |
| GET | `/auth/oauth2/{provider}` | 간편 로그인 시작 (`kakao`·`naver`·`google` 인가 화면으로 리다이렉트) | 공개 | FR-CM-003 | P2 | |
| GET | `/auth/oauth2/{provider}/callback` | 인가 코드 처리 → 계정 확인 → `/#/login?social={provider}`로 복귀 (임시 토큰은 HttpOnly 쿠키) | 공개 | FR-CM-003 | P2 | |
| POST | `/auth/social-accounts/link` | 처음 쓰는 소셜 계정을 기존 계정에 연결 (ID/PW 재확인) | 임시 토큰 | FR-CM-003 | P2 | |
| DELETE | `/auth/social-accounts/{provider}` | 소셜 계정 연결 해제 (비밀번호 또는 다른 로그인 수단이 남아 있을 때만) | 로그인 | FR-CM-003 | P2 | |
| POST | `/auth/tenant-session` | 학원 선택 → Access/Refresh 토큰 발급 | 임시 토큰 | FR-CM-007 | P1 | ✅ |
| POST | `/auth/token/refresh` | 토큰 재발급 | Refresh | NFR-SEC-008 | P1 | ✅ |
| POST | `/auth/logout` | 로그아웃 (Refresh 폐기) | 로그인 | | P1 | |
| GET | `/auth/me` | 내 정보·현재 학원·권한 목록 | 로그인 | | P1 | ✅ |
| POST | `/auth/mfa/setup` · `/auth/mfa/enable` | OTP 등록 | 로그인 | FR-CM-004 | P1 | |
| POST | `/public/account/find-id` | 아이디 찾기 | 공개 | FR-CM-005 | P1 | |
| POST | `/public/account/password-reset` | 비밀번호 재설정 요청·확정 | 공개 | FR-CM-005 | P1 | |
| GET | `/public/invitations/{token}` | 초대 정보 확인 | 초대 토큰 | FR-CM-006 | P1 | |
| POST | `/public/invitations/{token}/accept` | 초대 수락 (가입 또는 기존 계정 연결) | 초대 토큰 | FR-CM-006 | P1 | |
| GET | `/public/terms?type=` | 현재 약관 조회 | 공개 | FR-CM-008 | P1 | |
| POST | `/auth/terms/agreements` | 개정 약관 재동의 | 로그인 | FR-PA-025 | P2 | |

## 2. 학원 백오피스 (`academy`)

### 2.1 대시보드·공통

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/dashboard` | 오늘의 현황 (범위는 data_scope에 따름) | DASHBOARD_READ | FR-AC-001, 002 | P1 | |
| GET | `/academy/notifications` | 상단 알림: 실제 데이터로 만든 확인할 일(발송 실패·포인트 부족·등하원 알림 미발송·미납·수강료 미등록·구독·재원생 한도)과 직원별 읽음 여부 | DASHBOARD_READ | FR-AC-001 | P1 | 구현 |
| POST | `/academy/notifications/read` | 알림 읽음 표시 (`keys[]`, 모두 읽음 포함) | DASHBOARD_READ | FR-AC-001 | P1 | 구현 |
| GET | `/academy/dashboard/shortcuts` | 대시보드 바로가기 (`configured=false`면 화면 기본값) | DASHBOARD_READ | FR-AC-001 | P1 | 구현 |
| GET | `/academy/jobs/{jobId}` | 비동기 작업 상태 | 로그인 | | P1 | |

### 2.2 학생

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/students` | 학생 목록 (상태·반·학년·학교·검색어 필터) | STUDENT_READ | FR-AC-012 | P1 | ✅ |
| POST | `/academy/students` | 학생 등록 (보호자, 수강료 `tuitions[]` 포함 — 반 항목은 반 배정도 함께. 수강료가 있으면 BILLING_WRITE도 필요) | STUDENT_WRITE | FR-AC-010, 016, 060 | P1 | ✅ |
| GET | `/academy/students/class-options` | 학생 등록 화면의 반 선택지 (기본 수강료·정원·현원) | STUDENT_WRITE | FR-AC-010, 060 | P1 | |
| GET | `/academy/students/{id}` | 학생 상세 | STUDENT_READ | FR-AC-013 | P1 | ✅ |
| PUT | `/academy/students/{id}` | 학생 수정 (기본 정보·기본 보호자. 연락처는 보낼 때만 변경) | STUDENT_WRITE | FR-AC-010 | P1 | ✅ |
| DELETE | `/academy/students/{id}` | 잘못 등록한 학생 삭제 (청구·출결·상담 등 기록이 있으면 409 → 퇴원 처리, 감사 로그) | STUDENT_WRITE | FR-AC-010 | P1 | |
| GET | `/academy/students/{id}/detail` | 학생 상세: 기본 정보·보호자(마스킹)·수강 반(학생 수강료)·출결·청구·상담·성적·형제 | STUDENT_READ | FR-AC-013 | P1 | 구현 |
| GET | `/academy/students/{id}/pii` | 개인정보 원문 조회 (감사 로그) | STUDENT_PII_READ | NFR-SEC-003 | P1 | 구현 |
| POST | `/academy/students/{id}/status-changes` | 휴원·복원·퇴원 처리 (휴원·퇴원: 반 배정 종료 + 학생 수강료 그 달까지, 복원: 재원생 한도 재검사) | STUDENT_WRITE | FR-AC-014 | P1 | ✅ 구현 |
| GET | `/academy/students/{id}/status-history` | 상태 변경 이력 | STUDENT_READ | FR-AC-014 | P1 | 구현 |
| POST | `/academy/students/{id}/guardians/{guardianId}/portal-invite` | 학부모 포털 초대 (72시간 링크, 문자 1P, 이전 링크 무효) | STUDENT_WRITE | FR-CM-006 | P1 | 구현 |
| GET | `/public/portal-invitations/{token}` | 초대 확인 (학원·보호자·자녀, 마스킹 번호) | 공개 | FR-CM-006 | P1 | 구현 |
| POST | `/public/portal-invitations/{token}/accept` | 가입(새 아이디) 또는 기존 계정 연결, 휴대폰 뒤 4자리 확인 | 공개 | FR-CM-006 | P1 | 구현 |
| GET | `/academy/students/{id}/timeline` | 수강·출결·성적·수납·상담 통합 이력 | STUDENT_READ | FR-AC-013 | P1 | |
| POST | `/academy/students/import` | 엑셀 일괄 등록 (비동기) | STUDENT_WRITE | FR-AC-011 | P1 | |
| GET | `/academy/students/import-template` | 일괄 등록 엑셀 양식 | STUDENT_WRITE | FR-AC-011 | P1 | |
| POST | `/academy/students/export` | 엑셀 다운로드 (비동기, 감사 로그) | STUDENT_EXPORT | FR-AC-012 | P1 | |
| GET/POST/PUT | `/academy/students/{id}/guardians[/{guardianId}]` | 보호자 관리 | STUDENT_WRITE | FR-AC-010 | P1 | |
| POST | `/academy/students/{id}/guardians/{guardianId}/invite` | 학부모 포털 초대 | STUDENT_WRITE | FR-CM-006 | P1 | |

### 2.3 상담·입학

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET/POST | `/academy/consultation-leads` | 상담 문의 목록·등록 | CONSULT_READ/WRITE | FR-AC-020 | P2 | |
| PUT | `/academy/consultation-leads/{id}` | 문의 수정·일정 예약·상태 변경 | CONSULT_WRITE | FR-AC-020 | P2 | |
| POST | `/academy/consultation-leads/{id}/convert` | 등록 학생으로 전환 | CONSULT_WRITE + STUDENT_WRITE | FR-AC-022 | P2 | |
| GET/POST | `/academy/consultation-notes` | 상담 기록 조회·등록 (`leadId` 또는 `studentId`) | CONSULT_READ/WRITE | FR-AC-021 | P2 | |
| GET | `/academy/consultation-requests` | 포털 상담 신청 목록 | CONSULT_READ | FR-PT-006 | P1 | |
| GET | `/academy/reports/consultation-conversion` | 유입 경로별 전환율 | REPORT_OPERATION | FR-AC-022 | P2 | |

### 2.4 수업

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET/POST/PUT | `/academy/subjects[/{id}]` | 과목 관리 | CLASS_READ/WRITE | FR-AC-030 | P1 | |
| GET/POST/PUT | `/academy/courses[/{id}]` | 과정·교재 관리 | CLASS_READ/WRITE | FR-AC-030 | P1 | |
| GET/POST/PUT | `/academy/classrooms[/{id}]` | 강의실 관리 | CLASS_READ/WRITE | FR-AC-031 | P1 | |
| GET | `/academy/class-groups` | 반 목록 | CLASS_READ | FR-AC-031 | P1 | ✅ |
| POST | `/academy/class-groups` | 반 생성 (주간 시간표 포함) | CLASS_WRITE | FR-AC-031 | P1 | ✅ |
| GET | `/academy/class-groups/{id}` | 반 상세 (수강생, 시간표) | CLASS_READ | FR-AC-031 | P1 | ✅ |
| PUT | `/academy/class-groups/{id}` | 반 수정 | CLASS_WRITE | FR-AC-031 | P1 | |
| POST | `/academy/class-groups/{id}/enrollments` | 학생 배정 | CLASS_WRITE | FR-AC-032 | P1 | ✅ |
| POST | `/academy/enrollments/{id}/end` | 배정 종료 (반 이동·제외) | CLASS_WRITE | FR-AC-032 | P1 | |
| GET | `/academy/timetable?from=&to=&view=class\|teacher\|classroom` | 시간표 조회 (충돌 표시 포함) | CLASS_READ | FR-AC-033 | P1 | ✅ |
| GET | `/academy/lessons?from=&to=&classGroupId=` | 수업 회차 목록 | CLASS_READ | FR-AC-033 | P1 | ✅ |
| POST | `/academy/lessons/{id}/cancel` | 휴강 (알림 옵션) | LESSON_WRITE | FR-AC-034 | P2 | |
| POST | `/academy/lessons` | 보강·추가 수업 등록 | LESSON_WRITE | FR-AC-034 | P2 | |

### 2.5 출결

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/lessons/{id}/attendance` | 회차 출결부 (수강생 + 현재 상태) | ATTENDANCE_READ | FR-AC-040 | P1 | ✅ |
| PUT | `/academy/lessons/{id}/attendance` | 회차 출결 일괄 저장 | ATTENDANCE_WRITE | FR-AC-040 | P1 | ✅ |
| GET | `/academy/attendance/stats?groupBy=student\|class&from=&to=` | 출결 통계 | ATTENDANCE_READ | FR-AC-043 | P1 | |
| GET | `/academy/checkin/lookup?studentNo=` | 출결 등록 앱: 학생 번호로 학생 확인 (이름·학년·오늘 마지막 기록·권장 동작) | CHECKIN_OPERATE | FR-AC-041 | P2 | 구현 |
| POST | `/academy/checkins` | 등원·하원 기록 (`KEYPAD`/`MANUAL`, 2분 안 중복 무시) → 보호자 알림 큐 + 수업 출결 자동 반영. 요금제 기능 `CHECKIN` | CHECKIN_OPERATE (MANUAL: ATTENDANCE_WRITE) | FR-AC-041, 042 | P2 | 구현 |
| GET | `/academy/checkins/recent` | 출결 등록 앱: 오늘 최근 기록 15건 (이름 가림) | CHECKIN_OPERATE | FR-AC-041 | P2 | 구현 |
| GET | `/academy/checkins?date=` | 등하원 현황: 학생별 등원·하원 시각·상태, 기록·알림 결과 | ATTENDANCE_READ | FR-AC-041, 042 | P2 | 구현 |
| DELETE | `/academy/checkins/{id}` | 잘못 누른 기록 삭제 (보낸 알림은 취소 안 됨) | ATTENDANCE_WRITE | FR-AC-041 | P2 | 구현 |

### 2.6 학습

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET/POST/PUT | `/academy/assignments[/{id}]` | 과제 관리 | LEARNING_READ/WRITE | FR-AC-050 | P2 | |
| PUT | `/academy/assignments/{id}/submissions` | 제출 현황 일괄 저장 | LEARNING_WRITE | FR-AC-050 | P2 | |
| GET/POST/PUT | `/academy/exams[/{id}]` | 시험 관리 | LEARNING_READ/WRITE | FR-AC-051 | P2 | |
| PUT | `/academy/exams/{id}/scores` | 점수 일괄 입력 | LEARNING_WRITE | FR-AC-051 | P2 | |
| GET | `/academy/exams/{id}/results` | 평균·석차 포함 결과 | LEARNING_READ | FR-AC-051 | P2 | |
| POST | `/academy/learning-reports/generate` | 월간 리포트 초안 생성 | LEARNING_WRITE | FR-AC-052 | P3 | |
| PUT | `/academy/learning-reports/{id}` · POST `.../publish` | 코멘트 작성·발송 | LEARNING_WRITE | FR-AC-052 | P3 | |

### 2.7 수납

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/student-tuitions` | 학생별 수강료 현황 (이번 달 기준, 학년·이름 필터) | BILLING_READ | FR-AC-060 | P1 | |
| GET/POST | `/academy/students/{id}/tuitions` | 학생 수강료 항목 목록·등록 | BILLING_READ/WRITE | FR-AC-060 | P1 | |
| PUT/DELETE | `/academy/students/{id}/tuitions/{tuitionId}` | 학생 수강료 수정·삭제 (청구된 항목은 삭제 불가 → 409) | BILLING_WRITE | FR-AC-060 | P1 | |
| POST | `/academy/students/{id}/tuitions/{tuitionId}/end` | 학생 수강료 청구 종료 (종료 월 지정) | BILLING_WRITE | FR-AC-060 | P1 | |
| GET | `/academy/students/{id}/tuitions/history` | 학생 수강료 변경 이력 | BILLING_READ | FR-AC-060 | P1 | |
| GET | `/academy/tuition/class-groups` | 반 기본 수강료 목록 (등록 학생 수·기본값과 다른 학생 수) | BILLING_READ | FR-AC-060 | P1 | |
| GET | `/academy/students/{id}/tuitions/estimate?month=` | 청구 월 예상 금액 (자동 할인 포함) | BILLING_READ | FR-AC-060 | P1 | |
| PUT | `/academy/class-groups/{id}/tuition` | 반 기본 수강료 변경 (`applyToStudents`: 기본값을 쓰던 학생 수강료도 변경) | BILLING_WRITE | FR-AC-060 | P1 | |
| GET/POST/PUT/DELETE | `/academy/discount-policies[/{id}]` | 할인 정책 (자동: SIBLING·LONG_TERM·MULTI_CLASS, 임의: MANUAL). 목록에 이번 달 적용 학생 수 | BILLING_READ/WRITE | FR-AC-060 | P1 | 구현 |
| PUT | `/academy/discount-policies/{id}/active` | 할인 정책 켜기·끄기 (다음 일괄 청구부터) | BILLING_WRITE | FR-AC-060 | P1 | 구현 |
| POST/DELETE | `/academy/students/{id}/discounts[/{discountId}]` | 학생 할인 적용 | BILLING_WRITE | FR-AC-060 | P1 | |
| POST | `/academy/invoices/monthly-batch/preview` | 월 일괄 청구 미리보기 | BILLING_WRITE | FR-AC-061 | P1 | ✅ |
| POST | `/academy/invoices/monthly-batch` | 월 일괄 청구 실행 (멱등) | BILLING_WRITE | FR-AC-061 | P1 | ✅ |
| GET | `/academy/invoices` | 청구서 목록 (월·상태·학생 필터) | BILLING_READ | FR-AC-061 | P1 | ✅ |
| POST | `/academy/invoices` | 개별 청구서 발행 | BILLING_WRITE | FR-AC-061 | P1 | |
| GET | `/academy/invoices/{id}` | 청구서 상세 (항목, 결제 내역) | BILLING_READ | FR-AC-061 | P1 | ✅ |
| POST | `/academy/invoices/{id}/cancel` | 청구 취소 (미결제만) | BILLING_WRITE | FR-AC-061 | P1 | |
| POST | `/academy/invoices/send` | 청구서·결제 링크 발송 (다건) | BILLING_WRITE + MESSAGE_SEND | FR-AC-062 | P1 | ✅ |
| POST | `/academy/invoices/{id}/payments` | 오프라인 수납 등록 (멱등) | PAYMENT_WRITE | FR-AC-063 | P1 | ✅ |
| GET | `/academy/payments` | 수납 내역 | BILLING_READ | FR-AC-063 | P1 | |
| POST | `/academy/payments/{id}/cancel` | 결제 취소 | PAYMENT_WRITE | FR-AC-063 | P1 | |
| GET | `/academy/invoices/overdue` | 미납자 목록 | BILLING_READ | FR-AC-064 | P1 | |
| POST | `/academy/invoices/reminders` | 미납 독촉 발송 | BILLING_WRITE + MESSAGE_SEND | FR-AC-064 | P1 | |
| POST | `/academy/payments/{id}/refund-quote` | 학원법 기준 환불 금액 계산 | BILLING_READ | FR-AC-065 | P2 | |
| POST | `/academy/refunds` · `/academy/refunds/{id}/approve` | 환불 요청·확정 | REFUND_APPROVE | FR-AC-065 | P2 | |
| GET | `/academy/payments/{id}/receipt` · `/academy/students/{id}/tuition-certificate` | 영수증·교육비 납입증명서 | BILLING_READ | FR-AC-066 | P2 | |
| GET/PUT | `/academy/settings/pg-account` | 학원 PG 가맹점 정보 | SETTINGS_WRITE | CL-001 | P1 | |

### 2.8 커뮤니케이션

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET/POST/PUT/DELETE | `/academy/message-templates[/{id}]` | 템플릿 관리 | MESSAGE_SEND | FR-AC-070 | P1 | |
| POST | `/academy/message-sends/estimate` | 수신자 수·예상 포인트 계산 | MESSAGE_SEND | FR-AC-071 | P1 | ✅ |
| POST | `/academy/message-sends` | 발송·예약 발송 (멱등) | MESSAGE_SEND | FR-AC-070, 071, 074 | P1 | ✅ |
| POST | `/academy/message-sends/{id}/cancel` | 예약 발송 취소 | MESSAGE_SEND | FR-AC-070 | P1 | |
| GET | `/academy/message-sends[/{id}]` | 발송 이력·수신자별 결과 | MESSAGE_READ | FR-AC-072 | P1 | |
| GET | `/academy/message-points` | 포인트 잔액·원장 | MESSAGE_READ | FR-PA-017 | P1 | |
| GET/POST/PUT/DELETE | `/academy/notices[/{id}]` | 포털 공지 | NOTICE_WRITE | FR-AC-073 | P1 | |

### 2.9 직원·권한

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/members?type=staff` | 직원 목록 | STAFF_READ | FR-AC-080 | P1 | |
| POST | `/academy/members/invitations` | 직원 초대 (한도 검사) | STAFF_WRITE | FR-AC-080 | P1 | |
| PUT | `/academy/members/{id}` | 역할·지점 변경, 비활성화 | STAFF_WRITE | FR-AC-080 | P1 | |
| GET/POST/PUT/DELETE | `/academy/roles[/{id}]` | 역할·권한 설정 | ROLE_WRITE | FR-AC-081 | P1 | |
| GET | `/academy/permissions` | 권한 코드 목록 | ROLE_WRITE | FR-AC-081 | P1 | |
| GET | `/academy/payroll/lesson-hours?month=` | 강사별 시수 | PAYROLL_READ | FR-AC-082 | P3 | |

### 2.10 통계

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/academy/reports/sales?from=&to=` | 월별 청구·수납·미수 | REPORT_SALES | FR-AC-090 | P1 | |
| GET | `/academy/reports/students?from=&to=` | 재원생 추이, 신규·퇴원 | REPORT_OPERATION | FR-AC-091 | P2 | |
| GET | `/academy/reports/operations` | 충원율, 강사별 담당 | REPORT_OPERATION | FR-AC-092 | P2 | |

### 2.11 학원 설정·구독

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET/PUT | `/academy/settings/profile` | 학원 정보 | SETTINGS_WRITE | FR-AC-100 | P1 | |
| GET/POST/PUT | `/academy/branches[/{id}]` | 지점 관리 | BRANCH_WRITE | FR-AC-101 | P3 | |
| GET/PUT | `/academy/settings/notification-rules` | 자동 알림 규칙 | SETTINGS_WRITE | FR-AC-102 | P2 | |
| PUT/DELETE | `/academy/settings/dashboard-shortcuts` | 대시보드 바로가기 저장(순서대로 전체 교체, 최대 12개)·기본값으로 되돌리기 | SETTINGS_WRITE | FR-AC-001 | P1 | 구현 |
| GET | `/academy/settings/billing-messages` | 수납 알림 설정 (청구서 발송·미납 안내별 문자/알림톡, 문구, 변수, 포인트 잔액) | BILLING_READ | FR-AC-062, 064 | P1 | 구현 (V13) |
| PUT | `/academy/settings/billing-messages/{kind}` | 수납 알림 저장 (`INVOICE_SEND`/`INVOICE_REMIND`; 알림톡은 템플릿 코드·본문 필수) | BILLING_WRITE | FR-AC-062, 064 | P1 | 구현 |
| POST | `/academy/invoices/send/preview` · `/academy/invoices/remind/preview` | 발송 전 확인: 받는 사람별 실제 메시지·제외 사유·포인트 (보내지 않음) | BILLING_READ | FR-AC-062, 064 | P1 | 구현 |
| GET/PUT | `/academy/settings/checkin-notify` | 등하원 알림: 발송 방법(NONE·SMS·ALIMTALK)·등원/하원 문구·알림톡 템플릿 코드 | SETTINGS_WRITE | FR-AC-042, 102 | P2 | 구현 |
| GET | `/academy/codes` | 화면용 공통코드: 사용 중인 그룹·코드 (학년·상태·결제 수단 등) | 학원 구성원 | 공통코드 | P1 | 구현 |
| GET/POST | `/academy/settings/code-groups` | 공통코드 그룹(header) 목록·추가 | SETTINGS_WRITE | 공통코드 | P1 | 구현 |
| PUT/DELETE | `/academy/settings/code-groups/{groupCode}` | 그룹 수정·삭제 (시스템 그룹은 삭제·사용 중지 불가) | SETTINGS_WRITE | 공통코드 | P1 | 구현 |
| GET/PUT | `/academy/settings/code-groups/{groupCode}/codes` | 그룹의 코드(detail) 조회·일괄 저장 (빠진 코드 삭제. 시스템 그룹은 코드 추가·삭제·사용 중지 불가) | SETTINGS_WRITE | 공통코드 | P1 | 구현 |
| GET | `/academy/subscription` | 현재 구독·사용량·다음 결제일 | SUBSCRIPTION_MANAGE | FR-AC-103 | P1 | ✅ |
| GET | `/academy/plans` | 선택 가능한 요금제 | SUBSCRIPTION_MANAGE | FR-AC-103 | P1 | ✅ |
| POST | `/academy/subscription/change/preview` | 변경 시 금액(일할)·한도 검사 | SUBSCRIPTION_MANAGE | FR-AC-103, 104 | P1 | |
| POST | `/academy/subscription/change` | 요금제 변경·체험 후 첫 결제 (멱등) | SUBSCRIPTION_MANAGE | FR-AC-103, 104 | P1 | ✅ |
| PUT | `/academy/subscription/payment-method` | 결제수단(빌링키) 변경 | SUBSCRIPTION_MANAGE | FR-AC-103 | P1 | |
| POST | `/academy/subscription/cancel` | 해지 예약 (기간 만료 시) | SUBSCRIPTION_MANAGE | FR-AC-103 | P1 | |
| GET | `/academy/subscription/invoices` | 구독료 청구 내역·영수증 | SUBSCRIPTION_MANAGE | FR-AC-103 | P1 | |
| POST | `/academy/data-exports` | 전체 데이터 내보내기 (비동기) | DATA_EXPORT | FR-AC-105 | P1 | |
| GET/POST | `/academy/support-tickets[/{id}/messages]` | 1:1 문의 | 로그인 (원장·직원) | FR-PA-021 | P2 | |
| GET | `/academy/platform-notices` | 운영사 공지 | 로그인 | FR-PA-020 | P1 | |

## 3. 학부모·학생 포털 (`portal`)

| 메서드 | 경로 | 설명 | 권한 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|---|
| GET | `/portal/me` | 보호자 이름·학원 이름 | PORTAL_READ | FR-PT-001 | P1 | 구현 |
| GET | `/portal/children` | 연결된 자녀 목록 (학생은 본인) | PORTAL_READ | FR-PT-007 | P1 | ✅ 구현 |
| GET | `/portal/children/{studentId}/home` | 오늘 수업·최근 알림·미납 | PORTAL_READ | FR-PT-001 | P1 | ✅ 구현 |
| GET | `/portal/children/{studentId}/timetable` | 시간표 | PORTAL_READ | FR-PT-002 | P1 | 구현 |
| GET | `/portal/children/{studentId}/attendance?month=` | 출결·등하원 이력 | PORTAL_READ | FR-PT-003 | P1 | 구현 (수업 출결, 최근 300건) |
| GET | `/portal/children/{studentId}/learning` | 과제·성적·리포트 | PORTAL_READ | FR-PT-004 | P2 | |
| GET | `/portal/children/{studentId}/invoices` | 청구서 목록 (항목 포함). 온라인 결제는 PG 연동(CL-001) 후 | PORTAL_PAY | FR-PT-005 | P1 | ✅ 구현 |
| GET | `/portal/notices` | 공지 (전체 + 자녀 반 대상) | PORTAL_READ | FR-PT-006 | P1 | 구현 |
| POST | `/portal/consultation-requests` | 상담 신청 | PORTAL_REQUEST | FR-PT-006 | P1 | |
| GET/PUT | `/portal/me/notification-settings` | 알림 수신 설정 | PORTAL_READ | FR-PT-008 | P1 | |

## 4. 결제 링크 (`public/pay`)

학부모가 알림톡의 링크로 로그인 없이 결제할 수 있게 합니다(FR-AC-062). 토큰은 청구서별 1회용이며 결제 완료·취소 시 무효화됩니다.

| 메서드 | 경로 | 설명 | 요구사항 | 우선 | 명세 |
|---|---|---|---|---|---|
| GET | `/public/pay/{token}` | 청구서 요약 (학원명, 학생명 마스킹, 금액) | FR-AC-062 | P1 | ✅ |
| POST | `/public/pay/{token}/prepare` | 결제 준비 (PG 결제창 파라미터) | FR-AC-062 | P1 | ✅ |
| POST | `/public/pay/{token}/confirm` | 결제 승인 확인 (멱등, PG 재조회) | FR-AC-062 | P1 | ✅ |

## 5. 플랫폼 운영 (`platform`)

| 메서드 | 경로 | 설명 | 요구사항 | 우선 |
|---|---|---|---|---|
| GET | `/platform/dashboard` | MRR·ARR·이탈률·결제 실패 | FR-PA-001 | P2 |
| GET | `/platform/tenants` · `/platform/tenants/{id}` | 학원 검색·상세·사용량 | FR-PA-002, 005 | P1 |
| POST | `/platform/tenants/{id}/status-changes` | 학원 상태 변경 (사유 필수) | FR-PA-003 | P1 |
| POST | `/platform/tenants/{id}/impersonations` | 대리 접속 시작 (학원 동의 확인) | FR-PA-004 | P2 |
| GET/POST/PUT | `/platform/plans[/{id}]` · `/platform/plans/{id}/features` | 요금제·기능 한도 | FR-PA-010, 011 | P1 |
| GET/POST/PUT | `/platform/coupons[/{id}]` | 쿠폰·프로모션 | FR-PA-012 | P2 |
| GET | `/platform/subscriptions` · `/platform/subscription-invoices` | 구독·청구 현황 | FR-PA-013 | P1 |
| POST | `/platform/subscription-invoices/{id}/retry` | 결제 수동 재시도 | FR-PA-014 | P1 |
| POST | `/platform/subscription-payments/{id}/refund` | 구독료 환불 | FR-PA-015 | P2 |
| POST | `/platform/subscription-invoices/{id}/tax-invoice` | 세금계산서 발행 | FR-PA-016 | P2 |
| POST | `/platform/tenants/{id}/message-points` | 포인트 충전·조정 | FR-PA-017 | P1 |
| GET/POST/PUT | `/platform/notices[/{id}]` · `/platform/faqs[/{id}]` | 공지·FAQ | FR-PA-020, 022 | P1/P2 |
| GET/POST | `/platform/support-tickets[/{id}/messages]` | 1:1 문의 답변 | FR-PA-021 | P2 |
| GET/POST/PUT | `/platform/operators[/{id}]` | 운영자 계정 | FR-PA-023 | P1 |
| GET | `/platform/audit-logs` | 감사 로그 (커서) | FR-PA-024 | P1 |
| GET/PUT | `/platform/integrations/social/{provider}` | 간편 로그인 키 조회(비밀 값은 끝 4자리)·저장(비밀 값 null = 유지) | FR-PA-026 | P2 |
| POST | `/platform/integrations/social/{provider}/test` | 간편 로그인 연결 테스트 | FR-PA-026 | P2 |
| GET/PUT | `/platform/integrations/messaging` | 알림톡·문자 대행사 설정 | FR-PA-026 | P2 |
| POST | `/platform/integrations/messaging/test` | 테스트 메시지 발송 | FR-PA-026 | P2 |
| POST | `/platform/integrations/messaging/test-sms` | 문자(SMS·LMS) 테스트 발송 (NHN Cloud: SMS 앱키·Secret 별도) | FR-PA-026 | P2 |
| GET/PUT | `/platform/tenants/{id}/messaging-channel` | 학원별 카카오톡 채널·발신 프로필 키 | FR-PA-026 | P2 |
| GET/POST | `/platform/terms` | 약관 버전 관리 | FR-PA-025 | P2 |

## 6. 웹훅 (`webhooks`)

| 메서드 | 경로 | 설명 | 요구사항 | 우선 |
|---|---|---|---|---|
| POST | `/webhooks/payments/{provider}` | 결제 상태 변경 (가상계좌 입금 등) | NFR-INT-003 | P1 |
| POST | `/webhooks/messages/{vendor}` | 메시지 발송 결과 | FR-AC-072 | P1 |

## 7. 스케줄 작업 (API 아님, 참고)

| 작업 | 주기 | 요구사항 |
|---|---|---|
| 수업 회차(`lesson`) 4주치 생성 | 매일 03:00 | FR-AC-033 |
| 구독 갱신 정기결제 | 매시간 | FR-PA-013 |
| 구독 결제 재시도 (1·3·7일) · PAST_DUE → SUSPENDED | 매시간 | FR-PA-014 |
| 체험 종료 처리·종료 3일 전 안내 | 매일 09:00 | FR-CM-001 |
| 예약 메시지 발송 | 매분 | FR-AC-070 |
| 미납 자동 독촉 | 매일 10:00 | FR-AC-064 |
| 수업 전 리마인더 | 매 10분 | FR-AC-102 |
| 해지 30일 경과 학원 데이터 파기 | 매일 04:00 | FR-AC-105 |
| 감사 로그 다음 달 파티션 생성 · 2년 경과 파티션 삭제 | 매월 1일 | NFR-SEC-007 |

## 8. 미리보기 화면 실제 연결 — 구현된 API (2026-10-14, sigma-d6)

> 설계: [01_real-data-connection.md](../04_screens/01_real-data-connection.md). 위 표의 계획 경로와 다른 곳은 아래가 실제 경로다.

| 영역 | 메서드 · 경로 | 권한 (요금제 기능) |
|---|---|---|
| 직원 | `GET/POST /academy/staff`, `PUT /academy/staff/{id}/status` | STAFF_READ / STAFF_WRITE |
| 권한 | `GET /academy/roles`, `PUT /academy/roles/{code}/permissions/{permission}` | STAFF_READ / ROLE_WRITE |
| 수업 설정 | `GET /academy/lesson-setup`, `POST/PUT/DELETE /academy/subjects[/{id}]`, `/academy/classrooms[/{id}]` | CLASS_READ / CLASS_WRITE |
| 반 | `GET/POST /academy/class-groups`, `GET /academy/class-groups/{id}/roster`, `POST /academy/class-groups/{id}/close` | CLASS_READ / CLASS_WRITE |
| 회차 | `GET /academy/lessons?date=` 또는 `?from=&to=` (정규 회차 자동 생성) | CLASS_READ |
| 출결 | `GET/PUT /academy/lessons/{id}/attendance`, `GET /academy/attendance/stats` | ATTENDANCE_READ / ATTENDANCE_WRITE |
| 상담 | `GET/POST /academy/leads`, `PUT /academy/leads/{id}/status`, `GET/POST /academy/leads/{id}/notes` | CONSULT_READ / CONSULT_WRITE (CONSULTATION) |
| 과제 | `GET/POST /academy/assignments`, `GET/PUT /academy/assignments/{id}/submissions` | LEARNING_READ / LEARNING_WRITE (LEARNING) |
| 시험 | `GET/POST /academy/exams`, `PUT /academy/exams/{id}/scores` | LEARNING_READ / LEARNING_WRITE (LEARNING) |
| 공지 | `GET/POST /academy/notices`, `PUT/DELETE /academy/notices/{id}` | MESSAGE_READ / NOTICE_WRITE |
| 학원 정보 | `GET/PUT /academy/settings/profile` | SETTINGS_WRITE |
| 자동 알림 | `GET/PUT /academy/settings/notification-rules` (등원·하원은 `/academy/settings/checkin-notify`) | SETTINGS_WRITE |
| 구독 | `GET /academy/subscription`, `POST /academy/subscription/change` (체험 중에만) | SUBSCRIPTION_MANAGE |
| 통계 | `GET /academy/reports` | REPORT_OPERATION |
| 운영 콘솔 | `GET /platform/dashboard`, `GET /platform/tenants`, `PUT /platform/tenants/{id}/status`, `GET /platform/plans`, `PUT /platform/plans/{code}` | 운영자 |
