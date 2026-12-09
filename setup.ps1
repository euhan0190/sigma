<#
  sigma 학원관리 SaaS — 새 PC 설치 스크립트 (Windows PowerShell 5.1+)

  사용:
    powershell -ExecutionPolicy Bypass -File .\setup.ps1                 # 설치 + 실행
    powershell -ExecutionPolicy Bypass -File .\setup.ps1 -DbDump C:\x.dump   # 운영 DB 덤프까지 복원
    powershell -ExecutionPolicy Bypass -File .\setup.ps1 -SkipFrontend   # 화면 빌드 생략(이미 dist 있음)

  하는 일:
    1) 필수 도구 확인 (Docker Desktop, Node.js 24+, JDK 25 — JDK가 없으면 Docker 안의 Gradle로 빌드)
    2) PostgreSQL 18 · Redis · Mailpit 컨테이너 실행 (05_src/docker-compose.yml)
    3) (선택) pg_dump -Fc 덤프를 로컬 sigma DB에 복원
    4) 화면 빌드 (npm ci → npm run build)
    5) 백엔드 WAR 빌드 (gradlew bootWar, 테스트 생략)
    6) 앱 컨테이너 실행 → http://localhost:8090 헬스 체크
#>
param(
    [string]$DbDump = "",
    [switch]$SkipFrontend,
    [switch]$SkipBackend
)

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Src  = Join-Path $Root "05_src"
$Fe   = Join-Path $Src "frontend"

function Step($msg) { Write-Host "`n==> $msg" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "`n[실패] $msg" -ForegroundColor Red; exit 1 }
function Have($cmd) { [bool](Get-Command $cmd -ErrorAction SilentlyContinue) }

# ---------------------------------------------------------------- 1) 도구 확인
Step "필수 도구 확인"
if (-not (Have docker)) { Fail "Docker Desktop 이 없습니다. 설치: winget install -e --id Docker.DockerDesktop (설치 후 Docker Desktop 실행)" }
docker info --format "{{.ServerVersion}}" *> $null
if ($LASTEXITCODE -ne 0) { Fail "Docker Desktop 이 실행 중이 아닙니다. Docker Desktop 을 켜고 다시 실행하세요." }
Write-Host "  Docker OK"

if (-not $SkipFrontend) {
    if (-not (Have node)) { Fail "Node.js 가 없습니다. 설치: winget install -e --id OpenJS.NodeJS.LTS (설치 후 새 터미널)" }
    $nodeMajor = [int]((node -v).TrimStart('v').Split('.')[0])
    if ($nodeMajor -lt 22) { Fail "Node.js 22 이상이 필요합니다 (현재 $(node -v))." }
    Write-Host "  Node $(node -v) OK"
}

# JDK 25 찾기: JAVA_HOME → ~/.jdks/jdk-25* → Program Files
$Jdk = $null
$cands = @()
if ($env:JAVA_HOME) { $cands += $env:JAVA_HOME }
$cands += Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter "*25*" -ErrorAction SilentlyContinue | ForEach-Object FullName
$cands += Get-ChildItem "C:\Program Files\Eclipse Adoptium", "C:\Program Files\Java", "C:\Program Files\Microsoft" -Directory -Filter "*25*" -ErrorAction SilentlyContinue | ForEach-Object FullName
foreach ($c in $cands) {
    $rel = Join-Path $c "release"
    if ((Test-Path $rel) -and ((Get-Content $rel -Raw) -match 'JAVA_VERSION="25')) { $Jdk = $c; break }
}
if ($Jdk) { Write-Host "  JDK 25: $Jdk" } else { Write-Host "  JDK 25 없음 → Docker(gradle:9.8.1-jdk25) 로 빌드합니다. (설치하려면: winget install -e --id EclipseAdoptium.Temurin.25.JDK)" -ForegroundColor Yellow }

# ---------------------------------------------------------------- 2) DB 컨테이너
Step "PostgreSQL · Redis · Mailpit 실행"
Push-Location $Src
docker compose up -d postgres redis mailpit
if ($LASTEXITCODE -ne 0) { Pop-Location; Fail "docker compose up 실패" }
$ok = $false
for ($i = 0; $i -lt 30; $i++) {
    docker exec sigma-postgres-1 pg_isready -U sigma_owner -d sigma *> $null
    if ($LASTEXITCODE -eq 0) { $ok = $true; break }
    Start-Sleep -Seconds 2
}
Pop-Location
if (-not $ok) { Fail "PostgreSQL 이 준비되지 않았습니다 (docker logs sigma-postgres-1 확인)" }
Write-Host "  PostgreSQL 준비됨 (localhost:5432/sigma)"

# ---------------------------------------------------------------- 3) 덤프 복원 (선택)
if ($DbDump) {
    Step "DB 덤프 복원: $DbDump"
    if (-not (Test-Path $DbDump)) { Fail "덤프 파일이 없습니다: $DbDump" }
    docker stop sigma-app-1 *> $null
    docker cp $DbDump sigma-postgres-1:/tmp/restore.dump
    docker exec sigma-postgres-1 psql -U sigma_owner -d postgres -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS sigma WITH (FORCE)" -c "CREATE DATABASE sigma OWNER sigma_owner"
    if ($LASTEXITCODE -ne 0) { Fail "DB 재생성 실패" }
    # 운영 DB 소유 롤(sigma)은 로컬에 없으므로 --no-owner. 그 롤 관련 GRANT 2건 오류는 정상이며 아래에서 다시 부여한다.
    docker exec sigma-postgres-1 sh -c 'pg_restore -U sigma_owner -d sigma --no-owner --role=sigma_owner /tmp/restore.dump 2>&1 | grep -iE "error" | grep -v "does not exist" ; rm -f /tmp/restore.dump; true'
    docker exec sigma-postgres-1 psql -U sigma_owner -d sigma -v ON_ERROR_STOP=1 -c "GRANT USAGE ON SCHEMA public TO sigma_app, sigma_platform; ALTER DEFAULT PRIVILEGES FOR ROLE sigma_owner IN SCHEMA public GRANT SELECT,INSERT,DELETE,UPDATE ON TABLES TO sigma_app, sigma_platform;"
    if ($LASTEXITCODE -ne 0) { Fail "권한 재부여 실패" }
    Write-Host "  복원 완료. (운영 데이터의 연락처는 운영 암호화 키로 되어 있어 로컬에서는 복호화되지 않습니다)" -ForegroundColor Yellow
}

# ---------------------------------------------------------------- 4) 화면 빌드
if (-not $SkipFrontend) {
    Step "화면 빌드 (npm ci → npm run build)"
    Push-Location $Fe
    cmd /c "npm ci --no-audit --no-fund"
    if ($LASTEXITCODE -ne 0) { Pop-Location; Fail "npm ci 실패" }
    if (Test-Path dist) { Remove-Item -Recurse -Force dist }
    cmd /c "npm run build"
    $rc = $LASTEXITCODE
    Pop-Location
    if ($rc -ne 0 -or -not (Test-Path (Join-Path $Fe "dist\index.html"))) { Fail "npm run build 실패" }
}

# ---------------------------------------------------------------- 5) 백엔드 빌드
if (-not $SkipBackend) {
    Step "백엔드 WAR 빌드 (bootWar, 테스트 생략)"
    Push-Location $Src
    if ($Jdk) {
        $env:JAVA_HOME = $Jdk
        cmd /c "gradlew.bat bootWar --no-daemon"
    } else {
        $p = $Src -replace '\\', '/'
        docker run --rm -v "${p}:/workspace/05_src" -v "$(($Root -replace '\\','/'))/07_docs:/workspace/07_docs" `
            -v sigma-gradle-cache:/home/gradle/.gradle -w /workspace/05_src `
            gradle:9.8.1-jdk25-noble ./gradlew bootWar --no-daemon
    }
    $rc = $LASTEXITCODE
    Pop-Location
    if ($rc -ne 0) { Fail "Gradle 빌드 실패" }
    if (-not (Test-Path (Join-Path $Src "build\libs\sigma-0.0.1-SNAPSHOT.war"))) { Fail "WAR 파일이 만들어지지 않았습니다" }
}

# ---------------------------------------------------------------- 6) 앱 실행
Step "앱 컨테이너 실행 (http://localhost:8090)"
Push-Location $Src
docker compose --profile app up -d --build app
$rc = $LASTEXITCODE
Pop-Location
if ($rc -ne 0) { Fail "앱 컨테이너 실행 실패" }

$healthy = $false
for ($i = 0; $i -lt 60; $i++) {
    try {
        $r = Invoke-WebRequest -UseBasicParsing -TimeoutSec 3 http://localhost:8090/actuator/health
        if ($r.StatusCode -eq 200) { $healthy = $true; break }
    } catch { }
    Start-Sleep -Seconds 2
}
if (-not $healthy) { Fail "헬스 체크 실패 — docker logs sigma-app-1 로 확인하세요" }

Write-Host @"

==================================================================
 설치 완료
   화면        : http://localhost:8090
   메일 확인   : http://localhost:8025 (Mailpit)
   DB          : localhost:5432/sigma  (sigma_owner / sigma_owner)
   새 DB 계정  : admin / admin123!   (플랫폼 관리자)
                 owner / owner123!   (데모 학원 원장)
   종료        : cd 05_src; docker compose --profile app down
==================================================================
"@ -ForegroundColor Green
