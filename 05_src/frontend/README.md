# sigma-frontend — 학원관리 SaaS 화면

Vue 3.5 · TypeScript · Vite 8 · Naive UI · ApexCharts 5 (필요한 차트만 등록) · Pinia · Vue Router (해시 라우팅)

## 실행

```bash
npm install
npm run dev        # http://localhost:5173  (/api 요청은 localhost:8080 백엔드로 프록시)
npm run build      # 타입 검사 + dist/ 생성
```

## 화면 구성 (01_specs/01_menu-structure.md 기준)

| 영역 | 경로 | 화면 |
|---|---|---|
| 공통 | `#/login`, `#/signup` | 로그인·학원 선택, 학원 개설(14일 체험) |
| 학원 백오피스 | `#/dashboard` | 대시보드 |
| | `#/students`, `#/students/:id` | 학생 목록·등록·상세(출결 히트맵, 성적, 수납, 상담) |
| | `#/consultations` | 상담 칸반 보드, 전환 퍼널 |
| | `#/classes`, `#/timetable`, `#/courses` | 반 관리, 주간 시간표(충돌 경고), 과목·강의실 |
| | `#/attendance`, `#/attendance/stats` | 출결 체크, 출결 현황 |
| | `#/learning/assignments`, `#/learning/exams` | 과제, 시험·성적 |
| | `#/billing/*` | 청구서, 월 일괄 청구, 미납, 수납 내역, 수강료·할인 |
| | `#/messages/*`, `#/notices` | 문자·알림톡 발송(미리보기), 발송 이력, 공지 |
| | `#/staff`, `#/staff/roles` | 직원, 권한 매트릭스 |
| | `#/reports` | 매출·학생·운영 통계 |
| | `#/settings`, `#/settings/subscription` | 학원 정보·자동 알림·데이터, 구독·결제 |
| 학부모 포털 | `#/portal/*` | 홈, 시간표, 출결, 수납(결제), 공지·상담 (모바일) |
| 운영 콘솔 | `#/platform/*` | 운영 현황(MRR), 학원 목록, 요금제 |

## 데이터

백엔드 API가 아직 없어 `src/api/mock/db.ts`의 **예시 데이터**를 씁니다(고정 시드, 새로고침하면 초기화).
화면은 `src/api/*.ts`의 서비스 함수만 호출하므로, API가 준비되면 함수 안을 `request()` 호출로 바꾸면 됩니다.
함수 이름은 `03_design/03_contracts/04_openapi.yaml`의 operationId를 따릅니다.

## 디자인 규칙

- 색 토큰: `src/styles/global.css` (다크 기본, 라이트 전환)
- 차트 색: `src/theme/palette.ts` — 검증된 범주형 팔레트를 순서대로, 과목별 색 고정(수학·영어·국어·과학)
- 상태(정상·주의·경고·위험)는 상태 색 + 아이콘 + 글자로 표시 (`StatusBadge`)
- 모든 차트 카드에 '표로 보기' 제공 (`ChartCard`)
- 새 차트 종류를 쓰면 `src/components/apex.ts`에 등록

## 배포 (톰캣)

`base: './'` + 해시 라우팅이라 컨텍스트 경로(`/sigma` 등)와 관계없이 동작합니다.
`dist/`를 백엔드 `src/main/resources/static/`으로 복사해 WAR에 함께 넣는 방식을 권장합니다 (배포 작업 시 Gradle 태스크로 자동화).
