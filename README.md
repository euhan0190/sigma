# sigma — 학원관리 SaaS

Java 25 · Spring Boot 4.1.1 · PostgreSQL 18 · Vue 3 (Vite) · Android SMS 앱

| 폴더 | 내용 |
|---|---|
| `05_src/` | 백엔드(Spring Boot) 소스, `docker-compose.yml`, Gradle |
| `05_src/src/main/resources/db/migration/` | DB 스키마 (Flyway `V1`~`V55`). 앱이 시작할 때 자동 적용 |
| `05_src/frontend/` | 화면 (Vue 3 + Naive UI). 빌드 결과는 WAR 안에 함께 들어감 |
| `05_src/android-sms/` | 문자 발송용 Android 앱 |
| `07_docs/` | 사용자 문서 (`/docs/` 로 함께 배포) |
| `08_deploy/` | OCI 운영 서버 배포 스크립트·가이드 |
| `01_specs`~`04_tasks` | 요구사항·설계·작업 목록 |

---

## 새 PC 설치 (Windows)

### 1. 필수 프로그램

| 프로그램 | 설치 명령 (PowerShell) | 비고 |
|---|---|---|
| Git | `winget install -e --id Git.Git` | |
| Docker Desktop | `winget install -e --id Docker.DockerDesktop` | 설치 후 **실행**해 두기 |
| Node.js 24 | `winget install -e --id OpenJS.NodeJS.LTS` | 화면 빌드 |
| JDK 25 (선택) | `winget install -e --id EclipseAdoptium.Temurin.25.JDK` | 없으면 Docker 안의 Gradle로 빌드 |

설치 후 **새 터미널**을 열어야 PATH가 반영됩니다.

### 2. 받기 + 설치 (한 번에)

```powershell
git clone https://github.com/euhan0190/sigma.git C:\projects\claude\sigma
cd C:\projects\claude\sigma
powershell -ExecutionPolicy Bypass -File .\setup.ps1
```

`setup.ps1` 이 하는 일:
1. 필수 도구 확인
2. PostgreSQL 18 · Redis · Mailpit 컨테이너 실행
3. 화면 빌드 (`npm ci` → `npm run build`)
4. 백엔드 WAR 빌드 (`gradlew bootWar`)
5. 앱 컨테이너 실행 후 헬스 체크

### 3. 접속

| 대상 | 주소 / 계정 |
|---|---|
| 화면 | http://localhost:8090 |
| 플랫폼 관리자 | `admin` / `admin123!` (빈 DB에서 자동 생성) |
| 데모 학원 원장 | `owner` / `owner123!` (빈 DB에서 자동 생성) |
| 메일 확인 (Mailpit) | http://localhost:8025 |
| PostgreSQL | `localhost:5432/sigma` · `sigma_owner` / `sigma_owner` |

종료: `cd 05_src; docker compose --profile app down` (데이터까지 지우려면 `-v`)

---

## 운영 데이터 가져오기 (선택)

빈 DB 대신 OCI 운영 DB 내용으로 시작하려면, SSH 키(`~/.ssh/sigma_oci`)가 있는 PC에서 덤프를 받아 복원합니다.

```powershell
ssh -i $HOME\.ssh\sigma_oci sigma@<OCI서버IP> "sudo -u postgres /usr/pgsql-18/bin/pg_dump -Fc sigmadb" > C:\temp\sigmadb.dump
powershell -ExecutionPolicy Bypass -File .\setup.ps1 -DbDump C:\temp\sigmadb.dump
```

- PowerShell 5.1의 `>` 는 바이너리를 깨뜨리므로 위 `ssh ... >` 는 **Git Bash** 에서 실행하세요.
- 운영 데이터의 학생·학부모 연락처는 운영 암호화 키(`SIGMA_PII_KEY_V1`)로 되어 있어 로컬에서는 복호화되지 않습니다.
- 로그인 계정 비밀번호도 운영 기준입니다.

---

## 개발 모드

```powershell
cd 05_src
docker compose up -d postgres redis mailpit         # DB만
$env:JAVA_HOME = "<JDK 25 경로>"
.\gradlew.bat bootRun --args='--spring.profiles.active=local'   # API :8080

cd frontend
npm run dev:real                                    # 화면 :5173 (API는 :8080 프록시)
```

테스트: `.\gradlew.bat test` (Docker 필요 — Testcontainers 가 PostgreSQL을 띄움)

자세한 백엔드 규칙(테넌트 격리·RLS·DB 롤)은 [`05_src/README.md`](05_src/README.md) 참고.

---

## 저장소에 없는 것 (별도로 옮겨야 함)

| 항목 | 위치 | 용도 |
|---|---|---|
| Android 서명키 | `05_src/android-sms/keystore/` (`sigma-sms.jks`, `keystore.properties`) | SMS 앱 릴리스 서명 |
| OCI SSH 키 | `~/.ssh/sigma_oci` | 운영 배포 (`08_deploy/05_deploy.ps1`) |
| 원본 자료 | `00_constitution/` (엑셀·CSV·SSO 정보) | 개인정보 포함 — 저장소 제외 |
| 운영 환경 변수 | OCI 서버 `/etc/sigma/sigma.env` | 운영 키 — 서버에만 보관 |
