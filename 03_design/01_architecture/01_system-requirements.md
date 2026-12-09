# 시스템 요구사항 (System Requirements)

> 프로젝트: 학원관리 SaaS (구독형)
> 문서 버전: v0.1 (초안) · 작성일: 2026-10-13
> 관련 문서: [요구사항 명세](../../01_specs/02_requirements.md)

## 1. 기술 스택

> 2026-10-13 Maven Central 기준으로 확인해 `05_src/build.gradle.kts`에 고정한 버전입니다.

### 1.1 백엔드

| 구분 | 기술 | 버전 | 비고 |
|---|---|---|---|
| 언어 | Java (OpenJDK, Eclipse Temurin) | **25 LTS** | Virtual Threads, Record, Pattern Matching 활용 |
| 프레임워크 | Spring Boot | **4.1.1** | Spring Framework 7.0.9, Hibernate 7.4, Jackson 3.1 |
| 웹 | Spring Web MVC | Boot 관리 | Virtual Threads 활성화 (`spring.threads.virtual.enabled=true`) |
| 보안 | Spring Security | 7.x (Boot 관리) | JWT, OAuth2 Client(카카오), 메서드 보안 |
| 데이터 접근 | Spring Data JPA / Hibernate | Hibernate 7.x (Boot 관리) | 복잡한 조회는 QueryDSL 또는 jOOQ |
| DB 마이그레이션 | Flyway | 12.4 (Boot 관리) | `src/main/resources/db/migration` |
| 검증 | Jakarta Bean Validation | Boot 관리 | |
| 배치 | Spring Batch | 6.x (Boot 관리) | 월 일괄 청구, 정기결제, 통계 집계 |
| 스케줄링 | Spring Scheduler + ShedLock | | 다중 인스턴스 중복 실행 방지 |
| API 문서 | springdoc-openapi | Boot 4 호환 버전 | OpenAPI 3.1 |
| 관측성 | Spring Boot Actuator, Micrometer, OpenTelemetry | Boot 관리 | |
| 모듈 구조 | Spring Modulith | 2.1.1 | 모듈 경계 검증 |
| 빌드 | Gradle (Kotlin DSL) | 9.8.1 | Wrapper 포함 |

### 1.1.1 프론트엔드 (CL-008 확정)

| 구분 | 기술 | 버전 | 비고 |
|---|---|---|---|
| 프레임워크 | Vue | 3.5 | Composition API, `<script setup>` |
| 언어·빌드 | TypeScript / Vite | 5.9 / 8.3 | vue-tsc 타입 검사 |
| UI | Naive UI | 2.45 | 다크·라이트 테마 |
| 차트 | ApexCharts (+ vue3-apexcharts) | 5.16 | 모듈 방식 — 쓰는 차트만 번들 |
| 상태·라우팅 | Pinia / Vue Router | 4 / 5 | 해시 라우팅(톰캣 컨텍스트 경로 무관) |
| 아이콘 | @lucide/vue | 1.56 | |

### 1.2 데이터베이스·인프라

| 구분 | 기술 | 버전 | 비고 |
|---|---|---|---|
| RDBMS | **PostgreSQL** | **18.6** | Row-Level Security로 테넌트 격리, JSONB, 파티셔닝 |
| 커넥션 풀 | HikariCP | Boot 관리 | |
| 캐시/세션 | Redis (또는 Valkey) | 8.x | 토큰 블랙리스트, 캐시, 분산 락 |
| 메시지 큐 | Redis Stream 또는 RabbitMQ | | 알림 발송 비동기 처리 (MVP는 DB Outbox + 스케줄러로 시작 가능) |
| 파일 저장소 | S3 호환 Object Storage | | 엑셀 업로드, 로고, 리포트 PDF |
| 컨테이너 | Docker, Kubernetes(또는 관리형 컨테이너 서비스) | | |
| CI/CD | GitHub Actions | | 빌드·테스트·이미지 배포 |

### 1.3 테스트

| 구분 | 기술 | 비고 |
|---|---|---|
| 단위 테스트 | JUnit Jupiter 6, AssertJ, Mockito | `06_tests/01_unit` 기준 |
| 통합 테스트 | Spring Boot Test, Testcontainers 2.0 (PostgreSQL 18.6) | 실제 DB로 RLS·마이그레이션 검증 |
| 수용 테스트 | Given/When/Then 시나리오 (요구사항 ID 연결) | `06_tests/03_acceptance` |
| 아키텍처 테스트 | ArchUnit 또는 Spring Modulith | 모듈 간 의존성 규칙 검증 |

### 1.4 외부 연동

| 구분 | 후보 | 용도 |
|---|---|---|
| PG | 토스페이먼츠 / 포트원 | 구독 정기결제(빌링키), 학부모 수강료 결제 |
| 메시징 | 카카오 알림톡 + SMS 대행사 | 알림, 청구서 발송 |
| 인증 | 카카오 로그인, 휴대폰 본인인증 | 학부모 로그인, 본인 확인 |
| 세금계산서 | 전자세금계산서 발행 API | 구독료 세금계산서 |

---

## 2. 아키텍처 원칙

1. **모듈러 모놀리스로 시작**: 단일 Spring Boot 애플리케이션 안에서 도메인별 모듈로 나누고(Spring Modulith), 트래픽이 늘면 필요한 모듈만 분리합니다.
2. **멀티테넌시**: 공유 DB + 공유 스키마 + `tenant_id` 방식. 요청마다 `TenantContext`를 설정하고, 커넥션에 `SET app.tenant_id`를 적용해 PostgreSQL RLS 정책으로 한 번 더 격리합니다.
3. **API 우선**: 백엔드는 REST API(JSON)만 제공하고, 프론트엔드(백오피스·포털)는 별도 SPA로 구성합니다.
4. **외부 연동 격리**: PG·메시징은 포트/어댑터 구조로 분리합니다.
5. **멱등성**: 결제·웹훅·일괄 청구는 멱등 키로 중복 처리를 막습니다.

### 2.1 도메인 모듈 (안)

| 모듈 | 패키지 | 관련 메뉴 |
|---|---|---|
| 계정/인증 | `auth` | M-CM-* |
| 테넌트 | `tenant` | M-PA-02, M-AC-11 |
| 구독/빌링 | `subscription` | M-PA-03, M-PA-04, M-AC-11 |
| 학생 | `student` | M-AC-02 |
| 상담 | `consultation` | M-AC-03 |
| 수업 | `course` | M-AC-04 |
| 출결 | `attendance` | M-AC-05 |
| 학습 | `learning` | M-AC-06 |
| 수납 | `billing` | M-AC-07, M-PT-05 |
| 메시징 | `messaging` | M-AC-08 |
| 직원 | `staff` | M-AC-09 |
| 통계 | `report` | M-AC-10, M-PA-01 |
| 운영 | `platform` | M-PA-05, M-PA-06 |

---

## 3. 개발 환경

| 항목 | 요구사항 |
|---|---|
| JDK | Temurin 25 |
| IDE | IntelliJ IDEA (최신) |
| 로컬 DB | Docker Compose로 PostgreSQL 18, Redis 실행 |
| 코드 스타일 | Google Java Style 기반, Spotless로 자동 포맷 |
| 브랜치 전략 | GitHub Flow (main + feature 브랜치, PR 리뷰 필수) |

## 4. 운영 환경 (초기 규모 기준)

| 항목 | 사양 (안) |
|---|---|
| 애플리케이션 | 2 vCPU / 4GB × 2 인스턴스 이상 (오토스케일링) |
| DB | 관리형 PostgreSQL 18, 4 vCPU / 16GB, Multi-AZ, PITR 활성화 |
| Redis | 관리형, 2GB |
| 리전 | 국내 리전 (개인정보 국내 보관) |
