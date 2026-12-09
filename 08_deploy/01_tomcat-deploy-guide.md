# 운영 배포 가이드 — 톰캣(WAR) + PostgreSQL

> ⚠️ **현재 운영 중인 OCI 환경은 외부 톰캣이 아니라 systemd + nginx 구성입니다. [04_oci-deploy-guide.md](./04_oci-deploy-guide.md) 를 보세요.** 이 문서는 외부 톰캣에 배포할 때의 절차입니다.
> 대상: VM에 설치된 톰캣과 PostgreSQL에 Sigma를 배포
> 작성일: 2026-10-13 · 관련: [DB 초기화 SQL](./02_db-init.sql) · [setenv.sh 예시](./03_setenv.sh.example)

## 1. 필수 버전

| 구성 | 버전 | 확인 명령 | 비고 |
|---|---|---|---|
| Java | **25** (Temurin 권장) | `java -version` | Spring Boot 4.1 기준 |
| 톰캣 | **11.0 이상** | `$CATALINA_HOME/bin/version.sh` | Spring Boot 4는 Jakarta EE 11 / Servlet 6.1 필요. **톰캣 10.1 이하는 동작하지 않음** |
| PostgreSQL | **18** | `psql -c "select version()"` | `uuidv7()` 내장 함수 사용. contrib 패키지(btree_gist) 필요 |
| SMTP | 아무 메일 서버 | | 가입 인증번호 메일 발송 |

> 버전이 맞지 않으면 배포 전에 알려 주세요. 톰캣 10.1이면 Spring Boot 3.5로, PostgreSQL 17 이하이면 ID 생성 방식을 바꿔야 합니다.

## 2. 처음 한 번: DB 준비

DB 관리자(슈퍼유저)로 [02_db-init.sql](./02_db-init.sql)을 실행합니다. 비밀번호 3개는 반드시 바꿔서 실행합니다.

```bash
sudo -u postgres psql -v owner_pw="'...'" -v app_pw="'...'" -v platform_pw="'...'" -f 02_db-init.sql
```

만들어지는 롤:

| 롤 | 용도 | 특징 |
|---|---|---|
| `sigma_owner` | 테이블 소유자, DB 마이그레이션(Flyway) | 기동 시 스키마를 자동으로 만들고 갱신 |
| `sigma_app` | 학원·포털 API | **RLS 적용** — 다른 학원 데이터 접근 불가 |
| `sigma_platform` | 운영 콘솔·발송 처리기·로그인 | RLS 우회(BYPASSRLS) |

## 3. 빌드

```bash
cd 05_src/frontend && npm ci && npm run build      # 화면 (운영 모드: 실제 API 사용)
cd .. && ./gradlew build                            # 테스트 + build/libs/sigma-0.0.1-SNAPSHOT.war
```

- WAR 하나에 화면과 API가 함께 들어 있습니다.
- 테스트에는 Docker(Testcontainers)가 필요합니다. 테스트를 건너뛰려면 `./gradlew bootWar`를 씁니다.

## 4. 배포

```bash
cp build/libs/sigma-0.0.1-SNAPSHOT.war $CATALINA_HOME/webapps/ROOT.war   # https://도메인/ 으로 서비스
# 또는 sigma.war → https://도메인/sigma/ (화면은 상대 경로·해시 라우팅이라 그대로 동작)
cp 08_deploy/03_setenv.sh.example $CATALINA_HOME/bin/setenv.sh && vi $CATALINA_HOME/bin/setenv.sh
$CATALINA_HOME/bin/shutdown.sh; $CATALINA_HOME/bin/startup.sh
tail -f $CATALINA_HOME/logs/catalina.out
```

기동 로그에서 확인할 것:
- `Successfully applied N migrations ... now at version v3` — DB 스키마 생성
- `최고 관리자 계정 'xxx'을(를) 만들었습니다` — 첫 기동에만 나옴
- `Started SigmaApplication`

### 4.1 HTTPS (필수)

- 로그인 쿠키는 `Secure` 속성이라 **HTTPS에서만 동작**합니다(`SIGMA_COOKIE_SECURE=true`).
- 앞단에 Nginx·로드밸런서가 HTTPS를 처리하면, `X-Forwarded-Proto`·`X-Forwarded-For` 헤더를 넘겨 주세요. 애플리케이션이 `server.forward-headers-strategy=framework`로 인식합니다.

### 4.2 가상 스레드 (선택, 권장)

외부 톰캣에서는 `spring.threads.virtual.enabled` 설정이 적용되지 않습니다. 톰캣 `conf/server.xml`에서 직접 켭니다.

```xml
<Executor name="virtualThreadExecutor" className="org.apache.catalina.core.StandardVirtualThreadExecutor"/>
<Connector executor="virtualThreadExecutor" port="8080" protocol="HTTP/1.1" ... />
```

## 5. 첫 기동 후 할 일

1. `https://도메인/#/login`에서 `SIGMA_BOOTSTRAP_ADMIN_LOGIN_ID`로 로그인하면 **운영 콘솔 > 연동 설정**으로 들어갑니다.
2. ⚠️ 관리자 비밀번호 변경 화면은 아직 없습니다. 첫 로그인을 확인한 뒤 `setenv.sh`에서 `SIGMA_BOOTSTRAP_ADMIN_*` 줄을 지우고 재기동합니다(이후에는 사용되지 않음).
3. **연동 설정 > 메시지 발송**에서 알림톡 대행사 키를 넣고 테스트 발송합니다(6장).
4. **학원별 카카오톡 채널** 탭에서 학원마다 채널·발신 프로필 키와 메시지 포인트를 관리합니다.

## 6. 카카오 알림톡 실제 발송 준비

| 단계 | 하는 일 | 하는 곳 |
|---|---|---|
| ① | 카카오톡 채널(비즈니스 채널) 개설 | 카카오톡 채널 관리자센터 |
| ② | 대행사 가입: **NHN Cloud**(KakaoTalk Bizmessage) 또는 **솔라피** | 대행사 콘솔 |
| ③ | 대행사 콘솔에서 채널 연결 → 발신 프로필 키 발급 (NHN: senderKey / 솔라피: pfId) | 대행사 콘솔 |
| ④ | 알림톡 템플릿 등록 → 카카오 심사 승인 (보통 영업일 1~3일) | 대행사 콘솔 |
| ⑤ | 문자 대체 발송용 발신번호 사전 등록 | 대행사 콘솔 |
| ⑥ | Sigma 운영 콘솔 > 연동 설정 > 메시지 발송: 대행사, 앱키(API Key), Secret Key(API Secret), 발신번호, 공용 채널 ID·발신 프로필 키 입력 → 저장 | Sigma |
| ⑦ | 같은 화면 '연결 테스트': 받을 번호 + 승인된 템플릿 코드로 테스트 발송 → 휴대폰 수신 확인 | Sigma |
| ⑧ | 학원 화면 > 문자·알림톡 발송 > 템플릿 등록: 승인된 템플릿의 코드와 **본문을 글자 하나까지 똑같이** 입력 | Sigma (학원) |

- 대행사 API 주소: NHN `https://kakaotalk-bizmessage.api.nhncloudservice.com` (알림톡 v2.3), 솔라피 `https://api.solapi.com`. 방화벽에서 이 주소로 나가는 HTTPS를 열어 둡니다.
- 알림톡 1건 = 메시지 포인트 1P. 학원 개설 시 체험 100P가 지급되고, 운영 콘솔에서 충전합니다. 실패한 건은 자동으로 환원됩니다.
- **알림톡은 광고성 내용을 보낼 수 없습니다**(카카오 정책).

## 6-1. 문자(SMS) 발송·출결 등록 앱

- **문자**: 운영 콘솔 > 연동 설정 > 메시지 발송의 '문자(SMS·LMS) 발송'. NHN Cloud는 **Notification > SMS** 상품의 앱키·Secret Key가 알림톡과 따로 있습니다(솔라피는 같은 키). 발신번호는 대행사에 사전 등록한 번호. 방화벽에서 `https://api-sms.cloud.toast.com`(NHN SMS)도 엽니다. '문자 테스트'로 확인합니다.
- **등하원 알림**: 학원 화면 > 학원 설정 > 등하원 알림에서 발송 방법(사용 안 함·문자·카카오 알림톡)과 문구를 정합니다. 1건 1P.
- **출결 등록 앱(PWA)**: `https://도메인/#/checkin` 을 학원 입구 휴대폰·태블릿에서 열고 로그인 → 관리 메뉴(설정 버튼 길게 누르기) > 홈 화면에 설치. iPhone·iPad는 Safari 공유 → '홈 화면에 추가'.
  - 설치·화면 꺼짐 방지는 **HTTPS에서만** 동작합니다(로컬 `localhost` 제외).
  - 로그인은 Refresh 토큰으로 유지됩니다(14일, 앱이 켜져 있으면 10분마다 갱신 → 끊기지 않음). 비밀번호는 기기에 저장하지 않습니다.
  - 학원 입구 기기에는 원장 계정 대신 **'등하원 키오스크' 역할**(출결 등록만 가능) 계정을 쓰는 것을 권장합니다 (직원 초대 화면 구현 후).
  - 기기 절전·자동 잠금 설정도 '안 함'으로 두면 더 안정적입니다.

## 7. 운영 점검

| 항목 | 확인 |
|---|---|
| 헬스 체크 | `GET /actuator/health` → `{"status":"UP"}` |
| 보안 헤더 | 응답에 `Content-Security-Policy`, `Strict-Transport-Security`, `X-Frame-Options: DENY` |
| DB 백업 | PITR(시점 복구) 또는 매일 `pg_dump` + WAL 보관. **암호화 키(SIGMA_PII_*)도 별도로 안전하게 백업** — 키를 잃으면 연락처를 복호화할 수 없음 |
| 로그 | 감사 로그: `audit_log` 테이블 (로그인, 연동 설정 변경, 포인트 충전 등) |
| 서버 대수 | 로그인 횟수 제한이 서버 메모리 기준입니다. 서버를 2대 이상으로 늘리면 공유 저장소로 옮겨야 합니다. 발송 처리기는 여러 대여도 중복 발송하지 않습니다 |

## 8. 아직 운영 전 갖춰야 할 것

| 항목 | 상태 |
|---|---|
| 카카오 알림톡 발송 | ✅ 동작 (대행사 키 입력 후 실제 발송) |
| 원장 가입·로그인·학원 선택·로그아웃·세션 유지 | ✅ 동작 (이메일 인증) |
| 학생 등록·목록, 연동 설정, 메시지 포인트 | ✅ 동작 |
| 출결 등록 앱(PWA)·등하원 현황·등하원 알림(문자·알림톡)·수업 출결 자동 반영 | ✅ 동작 |
| 관리자 비밀번호 변경·2단계 인증(OTP) | ❌ 미구현 — 운영 콘솔을 인터넷에 열기 전에 필요 |
| 간편 로그인(카카오·네이버·구글) 실제 연동 | ❌ 키 저장만 가능, 로그인 흐름 미구현 |
| 반·출결·수납·결제(PG)·통계 등 나머지 업무 API | ❌ 화면은 '미리보기'(예시 데이터) |
| 구독 정기결제(PG) | ❌ 미구현 — 현재 모든 학원은 14일 체험 상태 |
| 약관 정식본 | ❌ 초안 — 법무 검토 후 등록 |
| 발송 결과(도달) 웹훅 반영 | ❌ 대행사 '접수'까지만 기록 |
