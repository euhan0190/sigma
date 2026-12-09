# OCI 서버 설치 현황 (인벤토리)

> 조사 시각: 2026-10-16 (서버에서 읽기 전용 명령으로 확인) · 조사 방법: `ssh -i ~/.ssh/sigma_oci sigma@138.2.114.80`
> 구축·재배포 절차는 [04_oci-deploy-guide.md](./04_oci-deploy-guide.md), 배포 스크립트는 [05_deploy.ps1](./05_deploy.ps1) 참고.
> **비밀번호·키 값은 이 문서에 적지 않습니다.** 환경변수는 이름만 적었습니다.

## 1. 인스턴스·OS

| 항목 | 값 |
|---|---|
| 접속 주소 | 홈페이지 `http://138.2.114.80/`, 학원관리 프로그램 `http://138.2.114.80/app/`, 사용자 문서 `/docs/` (HTTP 80, HTTPS 미적용). 2026-10-16부터 기본 주소가 홈페이지, 예전 `/#/…` 링크는 `/app/#/…` 로 자동 이동 |
| 리전 | `ap-chuncheon-1` (South Korea North) |
| 호스트 이름 | `instance-20261012-1911` (KVM 가상머신) |
| Shape | `VM.Standard.A1.Flex` — 2 OCPU (aarch64) |
| 메모리 | 10 GiB (사용 약 1.5 GiB) |
| 디스크 | `sda` 100 GB → `/` (`/dev/mapper/ocivolume-root`) 83 GB, 사용 12 GB (14%) |
| OS | Oracle Linux Server 9.8 |
| 커널 | `6.12.0-207.111.5.1.el9uek.aarch64` (UEK) |
| 시간대 | `Asia/Seoul` (KST, +0900), NTP 동기화 사용 |
| SELinux | Enforcing |
| 방화벽 | firewalld active — 허용 서비스 `ssh`, `http`, `https`, `dhcpv6-client` (추가 포트 없음) |

## 2. 설치 소프트웨어·버전·위치

| 구성 | 버전 | 설치 위치 / 패키지 | 서비스 |
|---|---|---|---|
| Java (런타임) | Temurin **JRE 25.0.4.1+1** (LTS, 2026-08-18) | `/opt/java/jdk-25.0.4.1+1-jre`, 링크 `/opt/java/current` | — |
| 애플리케이션 | sigma 0.0.1-SNAPSHOT (Spring Boot **4.1.1**, Build-Jdk 25) | `/opt/sigma/sigma.war` | `sigma.service` (enabled) |
| PostgreSQL | **18.6** (PGDG) | `postgresql18`, `postgresql18-server`, `postgresql18-contrib`, `postgresql18-libs` (`/usr/pgsql-18/bin`) | `postgresql-18` (enabled) |
| PostgreSQL 16 (미사용) | 16.15 (OL 모듈) | 패키지 남아 있음, 데이터 `/var/lib/pgsql/data` (47 MB) | `postgresql` (**disabled**) |
| nginx | **1.20.1** (`nginx-1.20.1-28.0.1.el9_8.6`) | `/etc/nginx/` | `nginx` (enabled) |

> PostgreSQL 16 패키지와 데이터는 최초 구축 때 남은 것으로 쓰지 않습니다. `psql` 이 16 바이너리로 잡힐 수 있으니 `export PATH=/usr/pgsql-18/bin:$PATH` 후 사용합니다.

## 3. 애플리케이션 (sigma)

| 항목 | 값 |
|---|---|
| 실행 파일 | `/opt/sigma/sigma.war` (103,771,207 bytes, 2026-10-15 18:27 배포) |
| SHA-256 | `5e77a749b405982c2e6911d4258b8b707669a57f17ddf5835abe1f4159e8e549` |
| 직전 버전(롤백용) | `/opt/sigma/sigma.war.bak` |
| 시작 클래스 | `com.sigma.SigmaApplication` |
| 실행 계정 | `sigma_svc` (uid 987, home `/opt/sigma`, `nologin`) |
| 환경변수 파일 | `/etc/sigma/sigma.env` (`600`, `sigma_svc` 소유) |
| systemd 유닛 | `/etc/systemd/system/sigma.service` |
| 리슨 포트 | `*:8080` (모든 인터페이스 — 방화벽이 8080을 막고 있어 외부에서는 nginx 80으로만 접근) |
| 로그 | `journalctl -u sigma` (journald 전체 사용량 약 65.5 MB) |

`sigma.service` 내용:

```ini
[Unit]
Description=Sigma
After=network.target postgresql-18.service
Wants=postgresql-18.service

[Service]
User=sigma_svc
EnvironmentFile=/etc/sigma/sigma.env
ExecStart=/opt/java/current/bin/java -Xms512m -Xmx2g -Duser.timezone=UTC -Dfile.encoding=UTF-8 -jar /opt/sigma/sigma.war
SuccessExitStatus=143
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

`/etc/sigma/sigma.env` 항목 (값이 비밀이 아닌 것만 값 표기):

| 이름 | 값 |
|---|---|
| `SIGMA_DB_URL` | `jdbc:postgresql://127.0.0.1:5432/sigmadb` |
| `SIGMA_DB_MIGRATION_USER` / `SIGMA_DB_MIGRATION_PASSWORD` | `sigma` / (비밀) |
| `SIGMA_DB_APP_USER` / `SIGMA_DB_APP_PASSWORD` | `sigma_app` / (비밀) |
| `SIGMA_DB_PLATFORM_USER` / `SIGMA_DB_PLATFORM_PASSWORD` | `sigma_platform` / (비밀) |
| `SIGMA_JWT_SECRET` | (비밀) |
| `SIGMA_PII_KEY_VERSION` | `1` |
| `SIGMA_PII_KEY_V1` | (비밀 — 연락처 암호화 키) |
| `SIGMA_PII_HASH_KEY` | (비밀) |
| `SIGMA_PUBLIC_BASE_URL` | `http://138.2.114.80` |
| `SIGMA_COOKIE_SECURE` | `false` (HTTPS 적용 시 `true`로) |
| `SIGMA_BOOTSTRAP_ADMIN_LOGIN_ID` / `SIGMA_BOOTSTRAP_ADMIN_PASSWORD` | `admin` / (비밀) |
| `SIGMA_BOOTSTRAP_DEMO_ENABLED` | `true` (데모 학원·예시 데이터 생성) |

> `SIGMA_PII_KEY_V1`·`SIGMA_PII_HASH_KEY` 를 잃으면 암호화된 연락처를 복호화·검색할 수 없습니다. DB 백업과 **별도 위치**에 보관하세요. systemd drop-in 은 없고 환경변수는 이 파일 하나에서만 읽습니다.

## 4. 데이터베이스 (PostgreSQL 18)

| 항목 | 값 |
|---|---|
| 데이터 디렉터리 | `/var/lib/pgsql/18/data` |
| 설정 파일 | `/var/lib/pgsql/18/data/postgresql.conf`, `pg_hba.conf` |
| listen | `localhost` : `5432` (외부 접속 불가) |
| 주요 설정 | `max_connections=100`, `shared_buffers=128MB`, `timezone=Asia/Seoul`, 인코딩 `UTF8` |
| 서버 로그 | `/var/lib/pgsql/18/data/log/` |

데이터베이스:

| DB | 소유자 | 인코딩 / Collate | 크기 |
|---|---|---|---|
| `sigmadb` | `sigma` | UTF8 / en_US.UTF-8 | 약 16 MB |
| `postgres` | `postgres` | UTF8 / en_US.UTF-8 | 약 8 MB |

롤:

| 롤 | 슈퍼유저 | BYPASSRLS | 로그인 | 용도 |
|---|---|---|---|---|
| `postgres` | O | O | O | 관리(peer 인증, `sudo -u postgres`) |
| `sigma` | X | X | O | Flyway 마이그레이션·테이블 소유자 |
| `sigma_app` | X | X | O | 학원·포털 API (RLS 적용) |
| `sigma_platform` | X | **O** | O | 운영 콘솔·로그인·발송 배치 |

- 확장: `btree_gist 1.8`, `plpgsql 1.0`
- 테이블 수(public): 95
- 마이그레이션(Flyway) 최신: **V25 study log** (2026-10-17 23:19 배포), V24 academy event, V23 progress plan
- `pg_hba.conf`: `local all all peer`, `host all all 127.0.0.1/32·::1/128 scram-sha-256` (복제 항목도 동일 규칙)

## 5. nginx

- 설정 파일: `/etc/nginx/conf.d/sigma.conf` (백업 `sigma.conf.bak-20261015-172549` — 변경 전 원본)
- 로그: `/var/log/nginx/` (root 권한 필요)

```nginx
server {
    listen 80;
    server_name 138.2.114.80;

    client_max_body_size 60m;          # 2026-10-15 20m → 60m (학습지 사진 제출)

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 300s;       # 2026-10-15 120s → 300s (AI 문제 생성)
    }
}
```

## 6. 계정·권한

| OS 계정 | uid | home | shell | 용도 |
|---|---|---|---|---|
| `sigma` | 1001 | `/home/sigma` | bash | SSH 로그인·배포 (키 `~/.ssh/sigma_oci`) |
| `sigma_svc` | 987 | `/opt/sigma` | nologin | 애플리케이션 실행 |
| `postgres` | 26 | `/var/lib/pgsql` | bash | DB |
| `nginx` | 986 | `/var/lib/nginx` | nologin | 웹 서버 |

`/etc/sudoers.d/`: `090-oca-vss-plugin-commands`, `100-oracle-cloud-agent-users`, `90-cloud-init-users`, **`90-sigma-claude`** — 현재 `sigma` 계정이 `NOPASSWD: ALL` 상태입니다. 04 가이드 7장처럼 배포에 필요한 명령만 허용하도록 좁히는 것을 권장합니다.

## 7. 열린 포트

| 주소 | 프로세스 | 외부 노출 |
|---|---|---|
| `0.0.0.0:80`, `[::]:80` | nginx | O (firewalld http) |
| `0.0.0.0:22`, `[::]:22` | sshd | O (firewalld ssh) |
| `*:8080` | java (sigma) | X (firewalld 차단) — `server.address=127.0.0.1` 로 묶으면 더 안전 |
| `127.0.0.1:5432`, `[::1]:5432` | postgres | X |
| `0.0.0.0:111`, `[::]:111` | rpcbind | X (firewalld 차단) |
| `127.0.0.1:44321`, `127.0.0.1:4330` | pmcd, pmlogger (성능 모니터링) | X |

## 8. 백업

| 파일 (`/var/backups/sigma/`, 디렉터리 700, 파일 600) | 시점 |
|---|---|
| `sigmadb-20261015-172549.dump` (403 KB) | AI 학습지 배포(V18~V20) 전 |
| `sigmadb-20261015-181233.dump` (464 KB) | 요청사항 배포(V21) 전 |
| `sigmadb-20261015-182707.dump` (477 KB) | 보호자 계정 기능 배포 전 |
| `sigmadb-20261017-224026.dump` (508 KB) | 진도표·학원 일정·시그마수학교실 셋업(V23~V24) 전 |
| `sigmadb-20261017-231858.dump` (589 KB) | 오늘 학습·학생 학습 리포트·학생 번호 직접 입력(V25) 전 |
| `sigmadb-20261017-232936.dump` | 시그마수학교실 반·수강 시작일을 2026-03-02로 당기기 전 |
| `sigmadb-20261017-235320.dump` | 출결 등록 앱 '오늘 학습' 탭(하원 전 진도 등록) 배포 전 |

- 형식: `pg_dump -Fc` (복원: `sudo -u postgres /usr/pgsql-18/bin/pg_restore -d sigmadb --clean <파일>`)
- **자동 백업 스케줄 없음** (root crontab 없음, `/etc/cron.d` 에는 OS 기본 `0hourly` 만). 백업이 서버 디스크 안에만 있으므로 외부 보관도 필요합니다.

## 9. 확인된 개선 필요 사항

1. **HTTPS 미적용** — 로그인·학원 AI API 키가 평문으로 오갑니다. 도메인 + 인증서 적용 후 `SIGMA_COOKIE_SECURE=true`, `SIGMA_PUBLIC_BASE_URL` 변경.
2. **sudo 권한 과다** — `90-sigma-claude` 의 `NOPASSWD: ALL` 정리.
3. **앱 8080 전체 인터페이스 리슨** — 방화벽이 막고 있지만 `127.0.0.1` 로 한정 권장.
4. **자동 DB 백업 없음** — 일 단위 `pg_dump` + 외부(Object Storage 등) 보관.
5. **데모 모드 켜짐** — 실운영 전 `SIGMA_BOOTSTRAP_DEMO_ENABLED=false` 및 데모 학원 정리.
6. **PostgreSQL 16 잔재** — 패키지·데이터(47 MB) 정리 가능(서비스는 disabled).

## 10. 다시 조사하는 명령

```bash
ssh -i ~/.ssh/sigma_oci sigma@138.2.114.80
cat /etc/oracle-release; uname -rm; nproc; free -h; df -h /
/opt/java/current/bin/java -version
export PATH=/usr/pgsql-18/bin:$PATH; postgres --version
sudo -u postgres psql -d sigmadb -c "select version, description, installed_on from flyway_schema_history order by installed_rank desc limit 5"
nginx -v; sudo cat /etc/nginx/conf.d/sigma.conf
sudo systemctl status sigma nginx postgresql-18
sudo ss -ltnp; sudo firewall-cmd --list-all
ls -l /opt/sigma /var/backups/sigma
```
