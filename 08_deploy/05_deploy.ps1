<#
.SYNOPSIS
    Sigma 자동 배포 — 로컬 빌드 → WAR 업로드 → 서버 재기동 → 헬스 체크 (실패 시 자동 롤백)

.DESCRIPTION
    OCI 인스턴스(Oracle Linux 9 / aarch64)에 systemd로 돌고 있는 sigma.service 를 갱신한다.
    서버 구성과 최초 설치 절차는 ./04_oci-deploy-guide.md 참고.

.PARAMETER SkipFrontend
    화면(Vue) 빌드를 건너뛴다. 백엔드만 고쳤을 때.

.PARAMETER SkipBuild
    빌드를 모두 건너뛰고 이미 만들어진 WAR를 올린다.

.PARAMETER Rollback
    직전 버전(/opt/sigma/sigma.war.bak)으로 되돌린다.

.PARAMETER Status
    배포하지 않고 서버 상태만 본다.

.EXAMPLE
    .\08_deploy\05_deploy.ps1
.EXAMPLE
    .\08_deploy\05_deploy.ps1 -SkipFrontend
.EXAMPLE
    .\08_deploy\05_deploy.ps1 -Status
.EXAMPLE
    .\08_deploy\05_deploy.ps1 -Rollback
#>
[CmdletBinding()]
param(
    [string]$ServerHost = "138.2.114.80",
    [string]$ServerUser = "sigma",
    [string]$KeyPath    = "$env:USERPROFILE\.ssh\sigma_oci",
    [string]$JavaHome   = "$env:USERPROFILE\.jdks\jdk-25.0.3+9",
    [switch]$SkipFrontend,
    [switch]$SkipBuild,
    [switch]$Rollback,
    [switch]$Status
)

$ErrorActionPreference = "Stop"
$ProgressPreference    = "SilentlyContinue"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$SrcDir   = Join-Path $RepoRoot "05_src"
$FrontDir = Join-Path $SrcDir "frontend"
$WarPath  = Join-Path $SrcDir "build\libs\sigma-0.0.1-SNAPSHOT.war"
$Target   = "$ServerUser@$ServerHost"
$SshOpts  = @("-i", $KeyPath, "-o", "BatchMode=yes", "-o", "ConnectTimeout=20")

function Write-Step([string]$Label) {
    Write-Host ""
    Write-Host "== $Label ==" -ForegroundColor Cyan
}

function Stop-WithError([string]$Message) {
    Write-Host ""
    Write-Host "실패: $Message" -ForegroundColor Red
    exit 1
}

function Invoke-Remote([string]$Command) {
    & ssh @SshOpts $Target $Command
    if ($LASTEXITCODE -ne 0) { Stop-WithError "원격 명령 실패 (exit $LASTEXITCODE)" }
}

# ---------------------------------------------------------------- 사전 점검
if (-not (Test-Path $KeyPath)) {
    Stop-WithError "SSH 키가 없습니다: $KeyPath`n   (키를 새로 만들려면 04_oci-deploy-guide.md 의 '접속 준비' 참고)"
}

& ssh @SshOpts $Target "true"
if ($LASTEXITCODE -ne 0) { Stop-WithError "서버에 접속할 수 없습니다: $Target" }

# ---------------------------------------------------------------- 상태 조회
if ($Status) {
    Write-Step "서버 상태"
    Invoke-Remote 'echo "--- sigma ---"; sudo systemctl is-active sigma; sudo systemctl show sigma -p ActiveEnterTimestamp --value; echo "--- nginx ---"; sudo systemctl is-active nginx; echo "--- postgresql-18 ---"; sudo systemctl is-active postgresql-18; echo "--- health ---"; curl -s http://127.0.0.1/actuator/health; echo; echo "--- 배포된 WAR ---"; ls -l /opt/sigma/'
    exit 0
}

# ---------------------------------------------------------------- 롤백
if ($Rollback) {
    Write-Step "직전 버전으로 롤백"
    Invoke-Remote 'set -e; test -f /opt/sigma/sigma.war.bak || { echo "백업이 없습니다"; exit 1; }; sudo systemctl stop sigma; sudo cp -f /opt/sigma/sigma.war.bak /opt/sigma/sigma.war; sudo chown sigma_svc:sigma_svc /opt/sigma/sigma.war; sudo systemctl start sigma'
    Write-Step "헬스 체크"
    Invoke-Remote 'for i in $(seq 1 40); do code=$(curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1/actuator/health || true); if [ "$code" = "200" ]; then echo "health OK"; exit 0; fi; sleep 2; done; echo "health FAIL"; exit 1'
    Write-Host ""
    Write-Host "롤백 완료: http://$ServerHost/" -ForegroundColor Green
    exit 0
}

# ---------------------------------------------------------------- 빌드
if (-not $SkipBuild) {
    if (-not (Test-Path $JavaHome)) {
        Stop-WithError "JDK 25를 찾을 수 없습니다: $JavaHome`n   -JavaHome 으로 경로를 지정하세요."
    }
    $env:JAVA_HOME = $JavaHome

    if (-not $SkipFrontend) {
        Write-Step "화면 빌드 (Vue, 운영 모드)"
        Push-Location $FrontDir
        try {
            if (-not (Test-Path (Join-Path $FrontDir "node_modules"))) {
                & npm ci
                if ($LASTEXITCODE -ne 0) { Stop-WithError "npm ci 실패" }
            }
            & npm run build
            if ($LASTEXITCODE -ne 0) { Stop-WithError "화면 빌드 실패" }
        } finally {
            Pop-Location
        }
    }

    Write-Step "WAR 빌드 (Spring Boot)"
    Push-Location $SrcDir
    try {
        # bootWar: 테스트 제외 (테스트는 Docker/Testcontainers 필요 — 'gradlew build' 로 따로 돌린다)
        & .\gradlew.bat bootWar --console=plain
        if ($LASTEXITCODE -ne 0) { Stop-WithError "WAR 빌드 실패" }
    } finally {
        Pop-Location
    }
}

if (-not (Test-Path $WarPath)) { Stop-WithError "WAR가 없습니다: $WarPath" }

# ---------------------------------------------------------------- WAR 검증
Write-Step "WAR 검증"
$JarExe = Join-Path $JavaHome "bin\jar.exe"
if (Test-Path $JarExe) {
    $entries = & $JarExe tf $WarPath
    if ($entries -notcontains "WEB-INF/classes/static/index.html") {
        Stop-WithError "WAR에 화면 리소스가 없습니다. frontend 빌드를 먼저 수행하세요 (-SkipFrontend 를 빼고 재실행)."
    }
    Write-Host "화면 리소스 포함 확인" -ForegroundColor Green
}
$sizeMb = [math]::Round((Get-Item $WarPath).Length / 1MB, 1)
Write-Host ("{0}  ({1} MB)" -f (Split-Path $WarPath -Leaf), $sizeMb)

# ---------------------------------------------------------------- 업로드
Write-Step "업로드 → $Target"
& scp @SshOpts $WarPath "${Target}:/tmp/sigma.war"
if ($LASTEXITCODE -ne 0) { Stop-WithError "업로드 실패" }

# ---------------------------------------------------------------- 교체·재기동
Write-Step "교체 및 재기동"
Invoke-Remote 'set -e; sudo systemctl stop sigma; sudo cp -f /opt/sigma/sigma.war /opt/sigma/sigma.war.bak; sudo mv /tmp/sigma.war /opt/sigma/sigma.war; sudo chown sigma_svc:sigma_svc /opt/sigma/sigma.war; sudo systemctl start sigma'

# ---------------------------------------------------------------- 헬스 체크
Write-Step "헬스 체크 (최대 80초)"
& ssh @SshOpts $Target 'for i in $(seq 1 40); do code=$(curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1/actuator/health || true); if [ "$code" = "200" ]; then echo "health OK"; exit 0; fi; sleep 2; done; echo "health FAIL"; exit 1'

if ($LASTEXITCODE -ne 0) {
    Write-Host ""
    Write-Host "헬스 체크 실패 — 직전 버전으로 되돌립니다." -ForegroundColor Yellow
    & ssh @SshOpts $Target 'sudo journalctl -u sigma --no-pager -n 60 | tail -40'
    & ssh @SshOpts $Target 'set -e; sudo systemctl stop sigma; sudo cp -f /opt/sigma/sigma.war.bak /opt/sigma/sigma.war; sudo chown sigma_svc:sigma_svc /opt/sigma/sigma.war; sudo systemctl start sigma'
    Stop-WithError "배포 실패 — 롤백했습니다. 위 로그를 확인하세요."
}

# ---------------------------------------------------------------- 완료
Write-Step "완료"
Invoke-Remote 'curl -s http://127.0.0.1/actuator/health; echo; ls -l /opt/sigma/'
Write-Host ""
Write-Host "배포 완료: http://$ServerHost/" -ForegroundColor Green
Write-Host "로그 보기 : ssh -i `"$KeyPath`" $Target 'sudo journalctl -u sigma -f'"
