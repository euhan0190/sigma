# CLAUDE.md — sigma 학원관리 SaaS

Claude Code가 이 저장소에서 작업할 때 따르는 안내입니다.

## 새 PC에 설치해 달라는 요청을 받으면

1. 필수 도구를 확인하고, 없으면 사용자에게 알린 뒤 winget 으로 설치한다 (README.md 의 "필수 프로그램" 표).
   - `docker info` 가 실패하면 Docker Desktop 을 켜 달라고 한다.
   - 설치 직후에는 PATH 가 반영되지 않으므로 새 셸에서 다시 확인한다.
2. 저장소 루트에서 `powershell -ExecutionPolicy Bypass -File .\setup.ps1` 을 실행한다.
   - 오래 걸린다(처음엔 Gradle·npm 다운로드). 타임아웃을 넉넉히(10분) 주거나 백그라운드로 실행한다.
   - 실패하면 출력된 `[실패]` 메시지 단계부터 원인을 찾는다. 앱 로그: `docker logs sigma-app-1`.
3. 운영 데이터가 필요하다고 하면 README.md 의 "운영 데이터 가져오기" 를 따른다. 로컬 DB 를 통째로 바꾸는 작업이므로 먼저 사용자에게 확인받는다.
4. 끝나면 http://localhost:8090/actuator/health 가 200 인지 확인하고 접속 주소·계정을 알려 준다.

## 구조와 명령

- 백엔드: `05_src` (Gradle, Java 25 toolchain). `.\gradlew.bat bootWar` → `05_src/build/libs/sigma-0.0.1-SNAPSHOT.war`
- 화면: `05_src/frontend` (`npm run build` → `dist`, WAR 의 `static/` 로 패키징됨). 화면을 바꾸면 **화면 빌드 → WAR 빌드 → 앱 컨테이너 재생성** 순서로 반영한다:
  `docker compose --profile app up -d --build app` (05_src 에서)
- WAR 는 `../07_docs` 를 `static/docs` 로 함께 넣는다. 05_src 만 따로 복사해 빌드하면 /docs/ 가 빠진다.
- DB 스키마 변경은 `05_src/src/main/resources/db/migration/V<다음번호>__설명.sql` 새 파일로만 한다. 이미 적용된 V 파일은 수정하지 않는다.
- 로컬 포트: 앱 8090(컨테이너) / bootRun 8080 / Vite 5173 / PostgreSQL 5432 / Mailpit 8025 / Redis 6379.

## 지켜야 할 것

- 테넌트 격리·RLS·DB 롤 규칙은 `05_src/README.md` 의 "테넌트 격리 규칙" 을 따른다.
- `npm run build` 는 Bash 나 `cmd /c` 로 실행한다. PowerShell 에서 `$ErrorActionPreference='Stop'` 상태면 Vite 의 stderr 경고 때문에 중단된다.
- Windows 에서 스크립트로 파일을 쓸 때 줄바꿈은 LF 로 쓴다 (Python 은 `newline="\n"`).
- 커밋 금지: 빌드 결과물, `00_constitution/` 원본 자료(개인정보), 키스토어·`*.jks`·`client_secret*.json`·운영 `.env`. `.gitignore` 에 이미 있으니 `git add -f` 로 우회하지 않는다.
- 운영 서버(OCI) 배포는 `08_deploy/05_deploy.ps1` (백업·헬스 체크·자동 롤백 포함). 사용자 요청 없이 운영에 배포하거나 운영 DB 를 바꾸지 않는다.
- `application-local.yml` 의 키는 로컬 전용이다. 운영 키는 서버의 `/etc/sigma/sigma.env` 에만 있다.
