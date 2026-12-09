# API 설계 규약 (API Conventions)

> 프로젝트: 학원관리 SaaS (구독형)
> 문서 버전: v0.1 (초안) · 작성일: 2026-10-13
> 관련: [권한 코드](./01_permission-codes.md) · [API 목록](./03_api-catalog.md) · [OpenAPI 명세](./04_openapi.yaml)

## 1. 기본 원칙

- REST + JSON, 문자 인코딩 UTF-8
- 버전은 URL 경로에 둡니다: `/api/v1/...`. 하위 호환이 깨지는 변경만 `v2`로 올립니다.
- 리소스는 복수형 kebab-case 명사: `/students`, `/class-groups`, `/message-sends`
- JSON 필드는 camelCase: `studentNo`, `billingMonth`
- 명세 우선(API First): [04_openapi.yaml](./04_openapi.yaml)을 먼저 고치고, 서버 코드와 프론트 클라이언트를 맞춥니다.

## 2. 경로 구분

| 접두사 | 사용자 | 인증 | DB 롤 |
|---|---|---|---|
| `/api/v1/auth/**` | 전체 | 일부 공개 | `sigma_platform` (로그인 시 소속 학원 조회) |
| `/api/v1/public/**` | 비로그인 (가입, 결제 링크, 초대 확인) | 없음 또는 1회용 토큰 | 용도별 |
| `/api/v1/academy/**` | 원장·직원·강사·키오스크 | JWT (학원 선택됨) | `sigma_app` (RLS) |
| `/api/v1/portal/**` | 학부모·학생 | JWT (학원 선택됨) | `sigma_app` (RLS) |
| `/api/v1/platform/**` | 플랫폼 운영자 | JWT + MFA | `sigma_platform` |
| `/api/v1/webhooks/**` | PG사, 메시징 대행사 | 서명 검증 | `sigma_platform` |

## 3. 인증과 학원(테넌트) 선택

```
1) POST /auth/login             → 소속 학원 목록 + 임시 토큰
2) POST /auth/tenant-session    → 선택한 학원이 들어간 Access/Refresh 토큰
3) 이후 요청: Authorization: Bearer <accessToken>
```

- **Access Token**: JWT, 유효 15분. 클레임: `sub`(userId), `tid`(tenantId), `mid`(memberId), `role`, `scope`(data_scope), `imp`(대리 접속 운영자 ID, 있을 때만)
- **Refresh Token**: 불투명 토큰, 유효 14일, 사용할 때마다 새로 발급(회전). 재사용이 감지되면 해당 사용자의 토큰을 모두 폐기합니다.
- **학원 ID는 헤더나 URL로 받지 않고 토큰의 `tid`만 신뢰**합니다. 요청마다 `tid`로 `SET LOCAL app.tenant_id`를 실행합니다.
- 권한 코드는 토큰에 넣지 않습니다. 원장이 권한을 바꾸면 바로 반영되도록 서버가 캐시(최대 60초)에서 조회합니다.
- 웹 클라이언트는 Refresh Token을 `HttpOnly; Secure; SameSite=Strict` 쿠키로 받습니다.

## 4. 요청·응답 형식

### 4.1 데이터 타입

| 타입 | 형식 | 예 |
|---|---|---|
| ID | UUID 문자열 | `"0192f3a1-7c2e-7b3a-9f1d-2a6b8c0d4e5f"` |
| 일시 | ISO 8601, 오프셋 포함 | `"2026-03-02T19:00:00+09:00"` |
| 날짜 | `YYYY-MM-DD` | `"2026-03-01"` |
| 연월 | `YYYY-MM` | `"2026-03"` |
| 금액 | 정수(원) | `270000` |
| 코드값 | 대문자 스네이크 | `"ENROLLED"` |

### 4.2 목록 조회 (페이지)

```
GET /api/v1/academy/students?status=ENROLLED&page=0&size=20&sort=name,asc
```

```json
{
  "content": [ { "id": "...", "name": "김민준" } ],
  "page": { "number": 0, "size": 20, "totalElements": 134, "totalPages": 7 }
}
```

- `size` 최대값은 100입니다.
- 감사 로그, 발송 이력처럼 계속 쌓이는 데이터는 커서 방식(`?cursor=...&size=50`, 응답에 `nextCursor`)을 씁니다.

### 4.3 개인정보 마스킹

- 연락처·생년월일은 기본적으로 마스킹해서 내려줍니다: `"010-****-5678"`
- 원문은 별도 엔드포인트로만 조회합니다: `GET /academy/students/{id}/pii` (권한 `STUDENT_PII_READ`, 감사 로그 `PII_VIEW` 기록)

### 4.4 동시 수정 방지

- 수정 대상 리소스는 응답에 `ETag`(버전)를 담고, 수정 요청은 `If-Match` 헤더를 보냅니다.
- 버전이 다르면 `412 PRECONDITION_FAILED`를 돌려줍니다.

### 4.5 멱등성

결제·청구·발송처럼 **두 번 실행되면 안 되는 POST**는 `Idempotency-Key` 헤더(UUID)를 필수로 받습니다.

| 대상 | 예 |
|---|---|
| 일괄 청구 | `POST /academy/invoices/monthly-batch` |
| 오프라인 수납 | `POST /academy/invoices/{id}/payments` |
| 결제 승인 | `POST /public/pay/{token}/confirm` |
| 메시지 발송 | `POST /academy/message-sends` |
| 구독 변경 | `POST /academy/subscription/change` |

- 같은 키로 다시 요청하면 처음 결과를 그대로 돌려줍니다(24시간 보관).
- 같은 키에 다른 본문을 보내면 `422 IDEMPOTENCY_KEY_REUSED`를 돌려줍니다.

### 4.6 비동기 작업

시간이 걸리는 작업(엑셀 일괄 등록, 전체 데이터 내보내기, 대량 발송)은 `202 Accepted`와 작업 ID를 돌려주고, 클라이언트가 상태를 조회합니다.

```
POST /academy/students/import     → 202 { "jobId": "...", "status": "QUEUED" }
GET  /academy/jobs/{jobId}        → { "status": "DONE", "result": { "success": 48, "failed": 2, "errorFileUrl": "..." } }
```

## 5. 오류 응답

[RFC 9457 Problem Details](https://www.rfc-editor.org/rfc/rfc9457) 형식을 씁니다(Spring `ProblemDetail`).

```json
{
  "type": "https://docs.sigma.example/errors/student-limit-exceeded",
  "title": "학생 수 한도 초과",
  "status": 403,
  "code": "STUDENT_LIMIT_EXCEEDED",
  "detail": "현재 요금제(Basic)의 재원생 한도 50명을 초과합니다.",
  "instance": "/api/v1/academy/students",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "errors": [ { "field": "phone", "message": "휴대폰 번호 형식이 아닙니다." } ]
}
```

| HTTP | 코드 | 상황 |
|---|---|---|
| 400 | `VALIDATION_FAILED` | 입력값 검증 실패 (`errors`에 필드별 사유) |
| 401 | `UNAUTHENTICATED` / `TOKEN_EXPIRED` | 인증 없음, 토큰 만료 |
| 403 | `PERMISSION_DENIED` | 역할 권한 없음 |
| 403 | `FEATURE_NOT_IN_PLAN` | 요금제에 없는 기능 |
| 403 | `TENANT_SUSPENDED` | 구독 정지 상태에서 쓰기 시도 |
| 403 | `STUDENT_LIMIT_EXCEEDED` / `STAFF_LIMIT_EXCEEDED` | 요금제 한도 초과 |
| 404 | `NOT_FOUND` | 없거나 데이터 범위 밖 |
| 409 | `CONFLICT` | 중복(학생 번호, 중복 배정, 중복 청구 등) |
| 409 | `INVALID_STATE` | 상태상 불가(이미 결제된 청구서 취소 등) |
| 412 | `PRECONDITION_FAILED` | `If-Match` 버전 불일치 |
| 422 | `IDEMPOTENCY_KEY_REUSED` | 같은 멱등 키에 다른 요청 |
| 422 | `INSUFFICIENT_POINTS` | 메시지 포인트 부족 |
| 423 | `ACCOUNT_LOCKED` | 로그인 5회 실패로 잠김 |
| 429 | `RATE_LIMITED` | 요청 한도 초과 |
| 500 | `INTERNAL_ERROR` | 서버 오류 (`traceId`로 추적) |
| 502 | `EXTERNAL_SERVICE_ERROR` | PG·메시징 연동 실패 |

- DB 제약 위반(유니크, EXCLUDE, CHECK)은 전역 예외 처리기에서 제약 이름으로 매핑해 `409 CONFLICT` 등으로 바꿉니다. DB 오류 메시지를 그대로 노출하지 않습니다.

## 6. 요청 한도 (Rate Limit)

| 대상 | 한도 |
|---|---|
| 로그인, 비밀번호 재설정, 인증번호 발송 | IP당 분당 10회 |
| 학원 API | 사용자당 분당 300회 |
| 결제 링크 공개 API | 토큰당 분당 20회 |

응답 헤더: `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset`

## 7. 웹훅 수신

- 서명 헤더를 검증하고, 실패하면 `401`을 돌려줍니다.
- 이벤트 ID로 중복 수신을 걸러냅니다(멱등).
- 처리는 아웃박스에 넣고 바로 `200`을 돌려줍니다. 실제 처리는 비동기로 합니다.
- 결제 결과는 웹훅만 믿지 않고, PG 조회 API로 한 번 더 확인합니다.

## 8. 문서화

- springdoc-openapi로 런타임 명세를 생성하고, CI에서 [04_openapi.yaml](./04_openapi.yaml)과 비교해 차이가 있으면 실패시킵니다.
- 프론트엔드는 OpenAPI 명세로 TypeScript 클라이언트를 자동 생성합니다.
