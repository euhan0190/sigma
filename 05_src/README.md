# sigma — 학원관리 SaaS 백엔드

Java 25 · Spring Boot 4.1.1 · PostgreSQL 18 · Gradle 9.8.1

설계 문서: [요구사항](../01_specs/02_requirements.md) · [데이터 모델](../03_design/02_data-model/01_data-model.md) · [API 규약](../03_design/03_contracts/02_api-conventions.md) · [작업 목록](../04_tasks/01_tasks.md)

## 실행

### 1) Docker만으로 실행 (JDK 설치 불필요)

```bash
# 빌드 + 테스트 (JDK 25 컨테이너, Testcontainers가 PostgreSQL 18을 띄움)
docker run --rm -v "$PWD:/workspace" -w /workspace \
  -v sigma-gradle-cache:/home/gradle/.gradle \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  gradle:9.8.1-jdk25-noble ./gradlew build

# DB·Redis·Mailpit + 앱 실행
docker compose --profile app up -d --build
```

> Windows Git Bash에서는 명령 앞에 `MSYS_NO_PATHCONV=1`을 붙이고, `$PWD` 대신 `C:/경로`와 `//var/run/docker.sock`을 씁니다.

### 2) IDE에서 실행 (JDK 25 필요)

```bash
docker compose up -d                       # DB·Redis·Mailpit만
./gradlew bootRun --args='--spring.profiles.active=local'
```

### 확인

| 대상 | 주소 |
|---|---|
| 헬스 체크 | http://localhost:8090/actuator/health (Docker) · http://localhost:8080 (bootRun) |
| Mailpit (메일 확인) | http://localhost:8025 |
| PostgreSQL | `localhost:5432/sigma` (마이그레이션 계정 `sigma_owner`) |

종료: `docker compose --profile app down` (데이터까지 지우려면 `-v`)

## 구조

```
src/main/java/com/sigma
├── SigmaApplication.java
└── shared/                 공통 기반 (Spring Modulith OPEN 모듈)
    ├── tenant/             TenantContext(ScopedValue), JWT tid → 컨텍스트 필터, 트랜잭션마다 app.tenant_id 설정
    ├── db/                 DB 롤 분리: 기본 DataSource(sigma_app, RLS) / PlatformDb(sigma_platform, RLS 우회)
    ├── security/           JWT(HS256) 리소스 서버 설정
    ├── error/              RFC 9457 오류 응답, ErrorCode, DB 제약 위반 변환
    └── crypto/             개인정보 AES-256-GCM 암호화, HMAC 검색 해시, 마스킹
src/main/resources/db/migration/V1__init.sql   스키마 기준 파일 (60개 테이블, RLS 48개)
```

## 테넌트 격리 규칙 (반드시 지킬 것)

1. 학원 데이터 조회·수정은 **반드시 트랜잭션 안에서** 한다. 트랜잭션 밖에서는 RLS 때문에 0건으로 보인다.
2. 학원 ID는 `TenantContext`에서만 얻는다. 요청 파라미터·헤더의 학원 ID를 믿지 않는다.
3. `PlatformDb`(RLS 우회)는 `shared`, `platform`, `auth`, `subscription` 모듈에서만 쓴다. `ArchitectureTest`가 검사한다.
4. 새 테이블에 `tenant_id`를 넣으면 같은 마이그레이션에서 RLS 정책과 `(tenant_id, id)` 복합 FK를 함께 만든다. `TenantIsolationIT`가 빠진 것을 잡아낸다.
5. 배치·비동기 작업은 `TenantContext.run(tenantId, ...)`으로 명시적으로 바인딩한다. 새 스레드로는 전파되지 않는다.

## 환경 변수 (운영)

| 변수 | 설명 |
|---|---|
| `SIGMA_DB_URL` | JDBC URL |
| `SIGMA_DB_MIGRATION_USER` / `_PASSWORD` | Flyway 계정 (테이블 소유자) |
| `SIGMA_DB_APP_USER` / `_PASSWORD` | `sigma_app` 계정 |
| `SIGMA_DB_PLATFORM_USER` / `_PASSWORD` | `sigma_platform` 계정 (BYPASSRLS) |
| `SIGMA_JWT_SECRET` | JWT 서명 키, Base64 32바이트 이상 |
| `SIGMA_PII_KEY_V1`, `SIGMA_PII_KEY_VERSION` | 개인정보 암호화 키(Base64 32바이트)와 현재 버전 |
| `SIGMA_PII_HASH_KEY` | 검색 해시 키, Base64 32바이트 이상 |

`application-local.yml`의 키는 로컬 전용입니다. 운영에서 쓰지 않습니다.
