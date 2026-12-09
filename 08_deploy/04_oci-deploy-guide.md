# OCI 배포 가이드 — 현행 운영 환경

> 대상: Oracle Cloud Infrastructure 컴퓨트 인스턴스 (systemd + 내장 톰캣 + nginx)
> 최초 구축: 2026-10-14 · 관련: [자동 배포 스크립트](./05_deploy.ps1) · [서버 환경변수 템플릿](./06_sigma.env.example) · [서버 설치 현황](./07_oci-server-inventory.md)
> 외부 톰캣(WAR)에 올리는 방식은 [01_tomcat-deploy-guide.md](./01_tomcat-deploy-guide.md) 참고. **현재 운영은 이 문서 기준입니다.**

## 1. 구성

```
인터넷 ──80/tcp──▶ nginx (X-Forwarded-* 전달)
                     └──▶ 127.0.0.1:8080  sigma.service  (java -jar sigma.war, JRE 25)
                             └──▶ 127.0.0.1:5432  PostgreSQL 18  /  sigmadb
```

화면(Vue)과 API가 WAR 하나에 들어 있어 배포 산출물은 파일 한 개입니다.

## 2. 인스턴스

| 항목 | 값 |
|---|---|
| 리전 | `ap-chuncheon-1` (South Korea North) |
| 인스턴스 | `instance-20261012-1911` |
| Shape | `VM.Standard.A1.Flex` (Ampere, **aarch64**) — 2 OCPU / 12 GB |
| OS | Oracle Linux 9.8 (`Oracle-Linux-9.8-aarch64-2026.09.18-0`) |
| 공인 IP | `138.2.114.80` |
| VCN | `vcn-javaserver` |
| 로그인 계정 | `sigma` (OCI 기본 `opc` 아님) |

> **아키텍처가 aarch64**입니다. JRE·PostgreSQL 패키지는 반드시 aarch64 빌드를 받아야 합니다.

## 3. 설치된 소프트웨어

| 구성 | 버전 | 비고 |
|---|---|---|
| Java | Temurin **JRE 25.0.4.1** | `/opt/java/current` (심볼릭 링크) |
| PostgreSQL | **18.6** (PGDG) | 포트 5432, `127.0.0.1`·`::1` 만 listen |
| nginx | 1.20.1 (OL AppStream) | 80 → 8080 리버스 프록시 |

> PostgreSQL은 **18 이상이 필수**입니다. 마이그레이션이 PG18 내장 `uuidv7()`를 PK 기본값으로 61곳에서 사용합니다.
> 초기에 설치돼 있던 PG 16은 `systemctl disable` 했고, 데이터는 `/var/lib/pgsql/data` 에 그대로 남아 있습니다(미사용).

## 4. 서버 배치

| 경로 | 내용 |
|---|---|
| `/opt/sigma/sigma.war` | 배포된 애플리케이션 |
| `/opt/sigma/sigma.war.bak` | 직전 버전 (롤백용) |
| `/etc/sigma/sigma.env` | 환경변수·비밀값 (`600`, `sigma_svc` 소유) |
| `/etc/systemd/system/sigma.service` | systemd 유닛 |
| `/etc/nginx/conf.d/sigma.conf` | nginx 사이트 설정 |
| `/var/lib/pgsql/18/data` | PostgreSQL 18 데이터 |

실행 계정은 로그인 계정과 분리된 시스템 계정 **`sigma_svc`** (`nologin`)입니다.

## 5. 데이터베이스

DB `sigmadb`, 롤 3개를 **반드시 분리**합니다. 하나로 합치면 테넌트 격리(RLS)가 깨집니다.

| 롤 | 용도 | 속성 |
|---|---|---|
| `sigma` | Flyway 마이그레이션 · 테이블 소유자 | `sigmadb` 소유 |
| `sigma_app` | 학원·포털 API | 소유자가 아니므로 **RLS 적용** |
| `sigma_platform` | 운영 콘솔·로그인·발송 배치 | **BYPASSRLS** |

> `sigma_app`·`sigma_platform` 은 **첫 기동 전에 슈퍼유저가 LOGIN 롤로 미리 만들어야 합니다.**
> V1 마이그레이션이 없을 때 `CREATE ROLE ... BYPASSRLS` 를 시도하는데, 마이그레이션 계정은 슈퍼유저가 아니라 실패합니다.

확장은 `btree_gist` 가 필요합니다(수강 기간 중복 방지 EXCLUDE 제약).

## 6. 계정

| 계정 | 역할 | 비밀번호 |
|---|---|---|
| `admin` | 최고 관리자 (운영 콘솔) | **저장소에 기록하지 않음** — 별도 보관 |
| `owner` | 원장 (데모 학원 '시그마 수학·영어학원') | `owner123!` — 데모 시드 |
| `teacher1`~`teacher3` | 강사 | `teacher123!` — 데모 시드 |
| `sigma` | 원장 (실 학원 '시그마수학교실') | `sigma123!` — 2026-10-17 운영 콘솔 '학원 개설'로 생성, 기초데이터는 [10_seed_sigma_math.py](./10_seed_sigma_math.py) |

- 운영 콘솔 > 학원(테넌트) > **학원 개설**(2026-10-17)로 본인 인증 없이 원장 계정과 학원을 만들 수 있습니다. 서버의 운영자 비밀번호를 꺼내지 않고 하려면 `sudo bash -c 'set -a; . /etc/sigma/sigma.env; python3 -'` 로 서버 안에서 `POST /api/v1/platform/academies` 를 부릅니다.
- 로그인 후 오른쪽 위 사용자 메뉴 > **비밀번호 변경**에서 바꿀 수 있습니다(2026-10-15). 비밀번호를 잊었을 때만 아래 9장처럼 `user_account.password_hash` 를 직접 교체합니다.
- `owner`·`teacher*` 는 `SIGMA_BOOTSTRAP_DEMO_ENABLED=true` 일 때만 생성되는 **예시 데이터**입니다. 실 데이터 전환 시 `false`로 되돌리고 데모 테넌트를 정리해야 합니다(자동으로 지워지지 않습니다).

## 7. 재배포 — 자동

로컬(Windows)에서 PowerShell로 실행합니다. 빌드 → 업로드 → 재기동 → 헬스 체크까지 한 번에 하고, **헬스 체크에 실패하면 직전 버전으로 자동 롤백**합니다.

```powershell
.\08_deploy\05_deploy.ps1                 # 전체 (화면 + 백엔드)
.\08_deploy\05_deploy.ps1 -SkipFrontend   # 백엔드만 고쳤을 때
.\08_deploy\05_deploy.ps1 -SkipBuild      # 이미 만든 WAR만 올릴 때
.\08_deploy\05_deploy.ps1 -Status         # 서버 상태만 확인
.\08_deploy\05_deploy.ps1 -Rollback       # 직전 버전으로 되돌리기
```

기본값은 스크립트 파라미터로 바꿀 수 있습니다 (`-ServerHost`, `-ServerUser`, `-KeyPath`, `-JavaHome`).

### 접속 준비 (최초 1회)

스크립트는 비밀번호 없는 SSH 키 접속을 전제합니다.

```powershell
ssh-keygen -t ed25519 -f "$env:USERPROFILE\.ssh\sigma_oci" -N '""' -C "deploy@sigma"
type "$env:USERPROFILE\.ssh\sigma_oci.pub"
```
출력된 공개키를 서버의 `~/.ssh/authorized_keys` 에 한 줄 추가합니다.

또한 `systemctl`·`cp` 에 sudo가 필요합니다. 비밀번호 없이 쓰려면 서버에서:
```bash
echo 'sigma ALL=(ALL) NOPASSWD: /usr/bin/systemctl, /usr/bin/cp, /usr/bin/mv, /usr/bin/chown, /usr/bin/journalctl' | sudo tee /etc/sudoers.d/90-sigma-deploy
sudo chmod 440 /etc/sudoers.d/90-sigma-deploy
```
> 배포에 필요한 명령만 허용하는 형태입니다. 작업용으로 `NOPASSWD: ALL` 을 열어 두었다면 끝난 뒤 반드시 좁히거나 지우세요.

## 8. 재배포 — 수동 (스크립트를 못 쓸 때)

```powershell
# 로컬
cd 05_src\frontend ; npm run build
cd ..              ; $env:JAVA_HOME="$env:USERPROFILE\.jdks\jdk-25.0.3+9" ; .\gradlew.bat bootWar
scp -i "$env:USERPROFILE\.ssh\sigma_oci" build\libs\sigma-0.0.1-SNAPSHOT.war sigma@138.2.114.80:/tmp/sigma.war
```
```bash
# 서버
sudo systemctl stop sigma
sudo cp -f /opt/sigma/sigma.war /opt/sigma/sigma.war.bak
sudo mv /tmp/sigma.war /opt/sigma/sigma.war
sudo chown sigma_svc:sigma_svc /opt/sigma/sigma.war
sudo systemctl start sigma
curl -s http://127.0.0.1/actuator/health
```

**화면을 먼저 빌드해야 합니다.** Gradle `processResources` 가 `frontend/dist` 를 WAR의 `static/` 으로 복사하므로, 순서가 바뀌면 빈 화면이 나갑니다.

## 9. 운영 명령

```bash
sudo systemctl status sigma            # 상태
sudo journalctl -u sigma -f            # 실시간 로그
sudo journalctl -u sigma -n 200        # 최근 로그
sudo systemctl restart sigma           # 재기동 (설정 변경 후)
curl -s http://127.0.0.1/actuator/health

sudo vi /etc/sigma/sigma.env           # 환경변수 변경 → 반드시 restart
sudo nginx -t && sudo systemctl reload nginx

export PATH=/usr/pgsql-18/bin:$PATH    # psql 이 PG16 바이너리로 잡히는 것 방지
```

### 관리자 비밀번호 교체 (비밀번호를 잊었을 때)

```bash
sudo dnf install -y httpd-tools
HASH=$(htpasswd -bnBC 10 "" '새비밀번호' | tr -d ':\n' | sed 's/^\$2y\$/\$2a\$/')
sudo -u postgres /usr/pgsql-18/bin/psql -d sigmadb \
  -c "update user_account set password_hash = '{bcrypt}${HASH}' where login_id = 'admin'"
```
저장 형식은 Spring Security `DelegatingPasswordEncoder` 기준의 `{bcrypt}$2a$...` 입니다.

## 10. 겪은 문제와 해결 (재구축 시 그대로 만남)

| 증상 | 원인 | 해결 |
|---|---|---|
| `psql: .s.PGSQL.5422 No such file` | PostgreSQL이 5422가 아니라 **5432**에서 동작 | 포트를 먼저 `ss -lntp` 로 확인 |
| 기동 시 `uuidv7()` 관련 실패 | PostgreSQL이 18 미만 | PGDG로 18 설치 |
| `Failed to download metadata for repo 'pgdg-common'` | Oracle Linux는 dnf 변수 `releasever_minor` 가 비어 있어 `rhel-9.-aarch64` 로 해석 | `/etc/yum.repos.d/pgdg-redhat-all.repo` 에서 `rhel-$releasever_major.$releasever_minor-` → `rhel-$releasever_major-` 로 치환 |
| 포트는 열었는데 외부 접속 불가 | OCI는 **방화벽이 2중** | ① VCN Security List 수신 규칙 ② 인스턴스 `firewall-cmd` — 둘 다 필요 |
| nginx 502 Bad Gateway | SELinux가 nginx의 백엔드 접속 차단 | `sudo setsebool -P httpd_can_network_connect 1` |
| `psql` 이 엉뚱한 버전 | PG16 바이너리가 PATH 우선 | `/usr/pgsql-18/bin` 을 PATH 앞에 둠 |

현재 VCN Security List에는 22 / 80 / 443 이 열려 있습니다. **8080은 외부에 열지 않습니다**(nginx 뒤 내부 전용).

## 11. 아직 남은 것

| 항목 | 상태 |
|---|---|
| HTTPS | ❌ 평문 HTTP. 443은 VCN에 열려 있으므로 도메인 확보 후 certbot + `SIGMA_COOKIE_SECURE=true` |
| SMTP | ❌ 미설정 — 원장 가입 인증번호 메일이 나가지 않음 |
| DB 백업 | ⚠️ `pg_dump` 스케줄 미구성. 배포 전 수동 백업: `/var/backups/sigma/sigmadb-<시각>.dump` (`-Fc`, 600). 복원: `pg_restore -d sigmadb --clean` |
| nginx | 2026-10-15 AI 학습지 배포로 `client_max_body_size 60m`(사진 제출 5장×10MB), `proxy_read_timeout 300s`(AI 문제 생성) 로 올림. 원본은 `sigma.conf.bak-<시각>` |
| 암호화 키 백업 | ⚠️ `SIGMA_PII_KEY_V1`·`SIGMA_PII_HASH_KEY` 를 DB 백업과 **별도 위치**에 보관할 것. 잃으면 연락처 복호화 불가 |
| 데모 데이터 | ⚠️ 운영 DB에 예시 학원·학생이 들어가 있음 |
| 서버 이중화 | 로그인 횟수 제한이 서버 메모리 기준 — 2대 이상이면 공유 저장소 필요 |
