# '미리보기' 화면 → 실제 데이터 연결 설계

> 작성일: 2026-10-13 · 작성: sigma-d6 세션
> 관련: [API 목록](../03_contracts/03_api-catalog.md) · [데이터 모델](../02_data-model/01_data-model.md) · [메뉴 구성](../../01_specs/01_menu-structure.md)

## 1. 목적과 원칙

예시 데이터(`frontend/src/api/mock/db.ts`)로만 보이던 화면을 백엔드 API와 PostgreSQL 실제 데이터에 연결한다.

| 원칙 | 내용 |
|---|---|
| 화면 형태 유지 | API 응답을 지금 화면이 쓰는 타입(`api/*.ts`의 반환 형태)과 같게 만든다. 화면은 꼭 필요한 곳만 고친다 |
| 영역별 전환 | `VITE_REAL_APIS`에 영역을 추가하면 그 영역의 화면이 실제 API를 쓴다. 개발 모드(예시 데이터)는 그대로 둔다 |
| 테넌트 격리 | 학원 API는 앱 롤(RLS)로만 접근한다. 운영 콘솔만 플랫폼 롤을 쓴다 |
| 빈 학원도 쓸 수 있게 | 실제 DB는 처음에 비어 있다. 예시 데이터에 의존하던 고정 ID(`sub-math`, `m-park` 등)를 없애고, 등록·수정 기능을 화면에 넣는다 |
| 로컬 데모 데이터 | `sigma.bootstrap.demo.enabled=true`(로컬)일 때 데모 학원에 강사·과목·강의실·반·수업 회차·출결·과제·시험·상담·공지를 만든다 |
| 다른 세션 소유 | 학생·수강료·청구·수납·대시보드 바로가기·알림(sigma-c2), 공통코드(sigma-b5)는 건드리지 않는다. 반 배정·해제는 `billing.StudentTuitions`를 거친다 |

## 2. 대상 화면과 순서

| 단계 | 화면 (경로) | 영역 | 백엔드 모듈 |
|---|---|---|---|
| 1 | 직원 목록 `/staff`, 권한 설정 `/staff/roles` | `staff` | `com.sigma.staff` |
| 1 | 과목·강의실 `/courses`, 반 관리 `/classes`, 시간표 `/timetable` | `classes` | `com.sigma.lesson` |
| 2 | 출결 체크 `/attendance`, 출결 현황 `/attendance/stats` | `classes` | `com.sigma.lesson` |
| 3 | 상담·입학 `/consultations` | `consult` | `com.sigma.consult` |
| 4 | 과제 `/learning/assignments`, 시험·성적 `/learning/exams` | `learning` | `com.sigma.learning` |
| 5 | 공지사항 `/notices` | `notices` | `com.sigma.notice` |
| 6 | 학원 설정(정보·자동 알림) `/settings`, 구독·결제 `/settings/subscription`, 통계·리포트 `/reports` | `settings`, `reports` | `com.sigma.settings` |
| 7 | 운영 현황 `/platform`, 학원(테넌트) `/platform/tenants`, 요금제 `/platform/plans` | `platform` | `com.sigma.platform` |
| 8 | 학부모 포털 `/portal/*` | `portal` | 보호자 계정·초대 흐름이 먼저 필요 (별도 단계) |

청구서·월 일괄 청구·미납·수납 내역·대시보드 지표는 sigma-c2 소유다. 넘겨받으면 같은 방식으로 진행한다.

## 3. 화면별 설계

### 3.1 직원·권한 (FR-AC-080~082)

| 기능 | API | 비고 |
|---|---|---|
| 직원 목록 | `GET /academy/staff` | 이름, 역할, 담당 과목, 연락처(가림), 이메일, 상태, 입사일 |
| 직원 등록 | `POST /academy/staff` | 로그인 아이디·임시 비밀번호로 계정을 바로 만든다(초대 메일 흐름은 이후). 요금제 `STAFF_LIMIT` 한도 검사. 같은 아이디가 이미 있으면 그 계정을 학원에 연결 |
| 상태 변경 | `PUT /academy/staff/{id}/status` | 사용/중지. 원장은 바꿀 수 없음 |
| 권한 표 | `GET /academy/roles` | 역할(MANAGER·STAFF·TEACHER) × 권한 코드 |
| 권한 변경 | `PUT /academy/roles/{code}/permissions/{permission}` | 원장 역할은 바꿀 수 없음. 바뀐 권한은 최대 60초 뒤 적용(권한 캐시) |

데이터: `tenant_member`에 `subject`(담당 과목) 열 추가.

### 3.2 수업: 과목·강의실·반·시간표 (FR-AC-030~034)

| 기능 | API | 비고 |
|---|---|---|
| 과목·과정·강의실·강사 | `GET /academy/lesson-setup` | 과목별 반 수, 과정(교재), 강의실 주간 사용 시간, 강사(TEACHER 역할) |
| 과목·강의실 등록·수정·삭제 | `POST/PUT/DELETE /academy/subjects`, `/academy/classrooms` | 쓰는 반이 있으면 삭제 불가 |
| 반 목록·상세 | `GET /academy/class-groups`, `GET /academy/class-groups/{id}/roster` | 요일·시간 텍스트, 정원, 수강생 수, 수강생 출석률 |
| 반 만들기 | `POST /academy/class-groups` | 과목·학년·강사·정원·기본 수강료·주간 시간표. 과정(course)은 반 이름으로 자동 생성 |
| 반 종료 | `POST /academy/class-groups/{id}/close` | 이후 회차는 만들지 않음 |
| 주간 시간표 | `GET /academy/lessons?from=&to=` | 강사·강의실 충돌 표시 |
| 하루 수업 | `GET /academy/lessons?date=` | 출결 체크 화면 |

**수업 회차 생성**: 반의 주간 시간표(`class_schedule`)로 회차(`lesson`)를 만든다. 조회한 기간이 '반 시작일 ~ 오늘+8주' 안이면 빠진 회차를 그때 만든다(같은 반·같은 시작 시각은 한 번만, 유일 인덱스). 시각은 한국 시간 기준.

데이터: `class_group.grade` 열, `lesson (class_group_id, starts_at)` 유일 인덱스(정규 수업).

### 3.3 출결 (FR-AC-040, 043)

| 기능 | API | 비고 |
|---|---|---|
| 출결부 | `GET /academy/lessons/{id}/attendance` | 그 회차 날짜에 수강 중인 재원생 + 현재 상태·메모 + 누적 출석률 |
| 출결 저장 | `PUT /academy/lessons/{id}/attendance` | 일괄 저장(있으면 수정). 등하원 앱이 자동 기록한 출결도 직원이 고칠 수 있다 |
| 출결 현황 | `GET /academy/attendance/stats` | 최근 8주 반별 주간 출석률, 30일 출결 구성, 결석 있는 학생(출석률 낮은 순) |

출석률 = (출석+지각+조퇴) / 체크한 출결.

### 3.4 상담·입학 (FR-AC-020~023)

`GET/POST/PUT /academy/leads`, `PUT /academy/leads/{id}/status`, `GET/POST /academy/leads/{id}/notes`. 연락처는 암호화 저장·가림 표시. 담당자는 직원 목록에서 고른다.

### 3.5 학습 (FR-AC-050~051)

과제: `GET/POST /academy/assignments`, 제출 현황 `GET/PUT /academy/assignments/{id}/submissions`.
시험: `GET/POST /academy/exams`, 점수 입력 `PUT /academy/exams/{id}/scores`. 평균·최고·최저·석차는 서버에서 계산.

### 3.6 공지사항 (FR-AC-073)

`GET/POST/PUT/DELETE /academy/notices`. 대상: 전체 또는 반(여러 개). 고정, 조회 수(`notice.view_count` 추가).

### 3.7 학원 설정·구독·통계

- 학원 정보 `GET/PUT /academy/settings/profile`: 학원 이름·대표자·사업자번호·학원 등록번호(tenant), 지점 이름·전화·주소(기본 branch). 대표자는 `tenant.representative_name`(V18)에 저장하고, 비어 있으면 원장 이름을 보여 준다
- 자동 알림 `GET/PUT /academy/settings/notification-rules`: `notification_rule` 켜기·끄기·옵션
- 구독 `GET /academy/subscription`: 현재 요금제·상태·체험 종료일·사용량(재원생·직원). 체험 중 요금제 변경은 PG 연동 전까지 '변경 예약'만 저장
- 통계 `GET /academy/reports`: 월별 재원생·신규·퇴원, 반별 정원 대비 수강생, 과목별 수강생, 상담 전환율

### 3.8 운영 콘솔

- 운영 현황 `GET /platform/dashboard`: 학원 수(상태별), 요금제별 학원 수, 월 반복 매출(MRR, 구독 가격 합), 최근 가입 학원
- 학원 목록 `GET /platform/tenants`, 상태 변경 `PUT /platform/tenants/{id}/status`
- 요금제 `GET /platform/plans`, 가격 변경 `PUT /platform/plans/{code}` (기존 구독 가격은 그대로, FR-PA-011)

## 4. DB 변경 (V10)

| 테이블 | 변경 |
|---|---|
| `tenant_member` | `subject text` (강사 담당 과목) |
| `class_group` | `grade text` |
| `lesson` | 유일 인덱스 `(class_group_id, starts_at) WHERE type = 'REGULAR'` (회차 중복 생성 방지) |
| `notice` | `view_count int` |

## 5. 검증

- 영역별 통합 테스트(Testcontainers): 등록 → 조회 → 수정, 다른 학원 데이터가 보이지 않는지(RLS), 권한 없는 역할 거부
- 실제 브라우저 E2E: 원장으로 각 화면 열기 → '미리보기' 띠가 사라졌는지, 데이터 등록·조회

## 6. 진행 현황 (2026-10-14)

| 단계 | 화면 | 상태 | 테스트 |
|---|---|---|---|
| 1 | 직원 목록·권한 설정 | ✅ 실제 연결 | `lesson/LessonStaffIT` |
| 1 | 과목·강의실(등록·수정·삭제 추가), 반 관리(반 종료 추가), 시간표 | ✅ 실제 연결 | `lesson/LessonStaffIT` |
| 2 | 출결 체크, 출결 현황 | ✅ 실제 연결 (등하원 앱의 자동 출결과 같은 데이터) | `lesson/LessonStaffIT`, `attendance/CheckinIT` |
| 3 | 상담·입학 | ✅ 실제 연결 (V11: 문의 메모) | `consult/ConsultLearningNoticeIT` |
| 4 | 과제(제출 현황 추가), 시험·성적(시험 등록·점수 입력 추가) | ✅ 실제 연결 | `consult/ConsultLearningNoticeIT` |
| 5 | 공지사항 | ✅ 실제 연결 | `consult/ConsultLearningNoticeIT` |
| 6 | 학원 설정(학원 정보·자동 알림), 구독·결제, 통계·리포트 | ✅ 실제 연결 | `settings/SettingsPlatformIT` |
| 7 | 운영 현황, 학원(테넌트), 요금제 | ✅ 실제 연결 | `settings/SettingsPlatformIT` |
| 9 | 대시보드 지표, 청구서, 월 일괄 청구(자동 할인), 미납·독촉, 수납 내역 | ✅ 실제 연결 (sigma-c2에서 이관, V12) | `billing/invoice/InvoiceDashboardIT` |
| 8 | 학부모 포털 (초대 → 가입 `/portal/join` → 로그인 → 홈·시간표·출결·수납·공지) | ✅ 실제 연결 (sigma-c2). 온라인 결제는 PG 연동(CL-001) 전이라 실제 모드에서는 납부 안내만 표시 | `portal/PortalApiIT` |
| 10 | 학생 상세 `/students/:id`(출결·청구·상담·성적·형제, 개인정보 원문 조회), 휴원·복원·퇴원, 할인 정책 관리 | ✅ 실제 연결 (sigma-c2) | `student/StudentStatusApiIT`, `billing/DiscountPolicyApiIT` |

알려진 한계
- 자동 알림 규칙(결석·청구·미납·리마인더·휴강)은 켜기·끄기만 저장된다. 실제 자동 발송은 등원·하원 알림만 동작한다.
- 직원 등록은 초대 메일 대신 임시 비밀번호 방식이다. 비밀번호 변경 화면은 아직 없다.
- 구독 요금제 변경은 체험 중에만 된다(결제 PG 연동 전).
- 학원 정보의 로고 변경, 데이터 내보내기는 아직 동작하지 않는다.
- 청구서 '발송'·미납 '독촉'은 보호자에게 문자로 안내한다(1건 1P). 학부모 결제 링크(온라인 결제, PG)는 아직 없다. 수납은 현장 수납(현금·이체·카드 단말기) 등록만 된다.
- 자동 할인: 2과목(MULTI_CLASS, 두 번째 반 항목), 장기 수강(LONG_TERM, 첫 항목), 형제(SIBLING, 첫 항목 — 예시 데이터에는 없던 규칙). 할인 정책 관리 화면(수강료 관리 > 할인 정책)에서 추가·수정·끄기·삭제할 수 있다. 임의 할인(MANUAL)은 자동 적용되지 않고 학생별 수강료의 개별 할인을 정할 때 고른다.
