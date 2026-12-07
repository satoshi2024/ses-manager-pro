<#
.SYNOPSIS
  CIと同じ条件でテストを実行し、CIとの差分（skipされたテスト）を明示する（Windows向け）.

.DESCRIPTION
  .github/workflows/ci.yml と同じコマンド・同じ判定を行う.
  各テストスイートの証跡アーカイブ・厳格合取判定・状態管理を外置ディレクトリで永続化する.

.EXAMPLE
  .\scripts\verify-like-ci.ps1
  .\scripts\verify-like-ci.ps1 -PreflightOnly
#>
param(
    [string[]]$MavenArgs = @(),
    [string]$MavenExecutable = '',
    [string]$BashExecutable = '',
    [string]$PwshExecutable = '',
    [switch]$PreflightOnly,
    [string]$EvidenceDir = '',
    [string]$CustomPitrWorkDir = '',
    [switch]$TargetedRun
)

$RunnerScriptPath = $PSCommandPath
$RunnerScriptRoot = $PSScriptRoot
$RunnerBoundParameters = $PSBoundParameters
if ($PSVersionTable.PSVersion.Major -le 5) {
    $utf8Strict = New-Object System.Text.UTF8Encoding -ArgumentList @($false, $true)
    $utf8Source = [System.IO.File]::ReadAllText($RunnerScriptPath, $utf8Strict)
    $bodyMarkerMatches = [System.Text.RegularExpressions.Regex]::Matches($utf8Source, '(?m)^# UTF8_BODY_START\r?$')
    if ($bodyMarkerMatches.Count -ne 1) {
        throw 'UTF-8 script body marker must occur exactly once.'
    }
    $bodyMarker = $bodyMarkerMatches[0]
    $utf8Body = [System.Management.Automation.ScriptBlock]::Create($utf8Source.Substring($bodyMarker.Index + $bodyMarker.Length))
    & $utf8Body
    return
}

# UTF8_BODY_START
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$utf8Console = New-Object System.Text.UTF8Encoding $false
[Console]::OutputEncoding = $utf8Console
$OutputEncoding = $utf8Console
$repoRoot = Split-Path -Parent $RunnerScriptRoot
Set-Location $repoRoot

$commonScriptPath = Join-Path $RunnerScriptRoot 'verify-ci-common.ps1'
if (-not (Test-Path -LiteralPath $commonScriptPath)) {
    Write-Error "FATAL: verify-ci-common.ps1 が見つかりません: '$commonScriptPath'."
    exit 1
}
$utf8NoBom = New-Object System.Text.UTF8Encoding $false
$commonContent = [System.IO.File]::ReadAllText($commonScriptPath, $utf8NoBom)
. ([ScriptBlock]::Create($commonContent))

$mvn = 'mvn'
$bundled = Join-Path $repoRoot 'apache-maven-3.9.6\bin\mvn.cmd'
if (-not [string]::IsNullOrWhiteSpace($MavenExecutable)) {
    $mvn = $MavenExecutable
} elseif (Test-Path -LiteralPath $bundled) {
    $mvn = $bundled
}

$bashExec = ''
if (-not [string]::IsNullOrWhiteSpace($BashExecutable)) {
    $bashExec = $BashExecutable
} else {
    $bashCandidates = @(
        'C:\Program Files\Git\bin\bash.exe',
        'C:\Program Files\Git\usr\bin\bash.exe'
    )
    $bashCommand = Get-Command bash -ErrorAction SilentlyContinue
    if ($null -ne $bashCommand) {
        $bashCandidates += $bashCommand.Source
    }
    foreach ($candidate in $bashCandidates) {
        if (-not [string]::IsNullOrWhiteSpace($candidate) -and (Test-Path -LiteralPath $candidate)) {
            $bashExec = $candidate
            break
        }
    }
}

Write-Host '=== 前提ツールの確認（CIとの差分） ===.'
$mavenVersionOut = [System.IO.Path]::GetTempFileName()
$mavenVersionErr = [System.IO.Path]::GetTempFileName()
try {
    $mavenVersionProcess = Start-Process -FilePath $mvn -ArgumentList '-v' -NoNewWindow -Wait -PassThru `
        -RedirectStandardOutput $mavenVersionOut -RedirectStandardError $mavenVersionErr
    $mavenVersionLine = Get-Content -LiteralPath $mavenVersionOut | Select-Object -First 1
    if (-not [string]::IsNullOrWhiteSpace($mavenVersionLine)) {
        Write-Host $mavenVersionLine
    }
    # JAVA_TOOL_OPTIONS等の正当なJVM診断は、native stderrをPowerShellのエラーstreamへ流さず表示する。
    Get-Content -LiteralPath $mavenVersionErr | ForEach-Object { Write-Host $_ }
    if ($mavenVersionProcess.ExitCode -ne 0) {
        throw "Mavenのバージョン確認に失敗しました (exit=$($mavenVersionProcess.ExitCode))."
    }
} finally {
    Remove-Item -LiteralPath $mavenVersionOut, $mavenVersionErr -Force -ErrorAction SilentlyContinue
}
if (Get-Command java -ErrorAction SilentlyContinue) {
    $tempJavaFile = [System.IO.Path]::GetTempFileName()
    try {
        $jProc = Start-Process -FilePath "java" -ArgumentList "-version" -NoNewWindow -Wait -PassThru -RedirectStandardError $tempJavaFile
        if (Test-Path -LiteralPath $tempJavaFile) {
            Get-Content -LiteralPath $tempJavaFile | Select-Object -First 1
        }
    } finally {
        Remove-Item -LiteralPath $tempJavaFile -Force -ErrorAction SilentlyContinue
    }
}

$dockerOk = $false
if (Get-Command docker -ErrorAction SilentlyContinue) {
    & docker info *> $null
    $dockerOk = ($LASTEXITCODE -eq 0)
}
if ($dockerOk) {
    Write-Host 'Docker : あり  -> mysql-tests profileを実行できます.'
} else {
    Write-Host 'Docker : なし  -> CI full suiteは実行できません.'
}

if (Get-Command node -ErrorAction SilentlyContinue) {
    Write-Host ('Node   : ' + (& node --version) + '  -> JS構文チェック(JsSyntaxCheckTest)が実行されます.')
} else {
    Write-Host 'Node   : なし  -> CI fast suiteは実行できません.'
}

$chromeOk = $false
$chromeCandidates = @(
    $env:CHROME_BIN,
    'C:\Program Files\Google\Chrome\Application\chrome.exe',
    'C:\Program Files (x86)\Google\Chrome\Application\chrome.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/snap/bin/chromium'
) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
foreach ($candidate in $chromeCandidates) {
    if (Test-Path -LiteralPath $candidate) {
        $chromeOk = $true
        Write-Host ('Chrome : ' + $candidate + '  -> browser demo (T093) gateが実行できます.')
        break
    }
}
if (-not $chromeOk) {
    Write-Host 'Chrome : なし  -> browser demo (T093) gateは実行できません.'
}

if (-not [string]::IsNullOrWhiteSpace($bashExec)) {
    Write-Host ('Bash   : ' + $bashExec + '  -> backup integration suiteを実行できます.')
} else {
    Write-Host 'Bash   : なし  -> backup integration suiteを実行できません.'
}

# Tools for the release self-tests in the fast suite (DeliveryToolScriptTest). jq and OpenSSL 3 are looked up
# through Bash, because those self-tests run in Bash (stdin is closed so that no probe waits for input).
# PowerShell 7 (pwsh) is looked up in PATH, or given with -PwshExecutable.
function Test-BashTool {
    param([string]$Probe)
    if ([string]::IsNullOrWhiteSpace($bashExec)) {
        return $false
    }
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $bashExec -c $Probe *> $null
        return ($LASTEXITCODE -eq 0)
    } catch {
        return $false
    } finally {
        $ErrorActionPreference = $previousPreference
    }
}
$jqOk = Test-BashTool 'jq --version < /dev/null'
$opensslOk = Test-BashTool 'openssl version < /dev/null | grep -q ^OpenSSL.[3-9]'
$pwshVersion = ''
$pwshPath = $PwshExecutable
if ([string]::IsNullOrWhiteSpace($pwshPath)) {
    $pwshCommand = Get-Command pwsh -ErrorAction SilentlyContinue
    if ($null -ne $pwshCommand) {
        $pwshPath = $pwshCommand.Source
    }
}
if (-not [string]::IsNullOrWhiteSpace($pwshPath)) {
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $pwshOutput = @(& $pwshPath -NoProfile -NonInteractive -Command '$PSVersionTable.PSVersion.ToString()' 2> $null)
        if ($LASTEXITCODE -eq 0 -and $pwshOutput.Count -gt 0 -and ("$($pwshOutput[0])".Trim() -match '^([7-9]|[1-9][0-9])\.')) {
            $pwshVersion = "$($pwshOutput[0])".Trim()
        }
    } catch {
        $pwshVersion = ''
    } finally {
        $ErrorActionPreference = $previousPreference
    }
}
$pwshOk = -not [string]::IsNullOrWhiteSpace($pwshVersion)
if ($jqOk) {
    Write-Host 'jq     : found in Bash  -> release job self-test (release-job-test.sh) runs.'
} else {
    Write-Host 'jq     : missing in Bash  -> CI fast suite cannot run (release-job-test.sh tests gh --jq with a real jq).'
}
if ($opensslOk) {
    Write-Host 'OpenSSL: 3 or later in Bash  -> signing self-test (verify-delivery-test.sh) runs.'
} else {
    Write-Host 'OpenSSL: no OpenSSL 3 in Bash  -> CI fast suite cannot run (verify-delivery-test.sh signs with a throwaway key).'
}
if ($pwshOk) {
    Write-Host ('pwsh   : ' + $pwshVersion + '  -> verify-delivery.ps1 is tested on PowerShell 7 as well.')
} else {
    Write-Host 'pwsh   : missing  -> CI fast suite cannot run (verify-delivery.ps1 must be tested on PowerShell 7).'
}
Write-Host ''

if ($PreflightOnly) {
    Write-Host 'PreflightOnly: 前提ツール確認まで正常に完了しました.'
    exit 0
}

# ------------------------------------------------------------------------------
# 1. 引数と作業ツリーの厳格事前検証.
# ------------------------------------------------------------------------------
if (-not $TargetedRun) {
    Assert-ValidMavenArgs -ArgsList $MavenArgs
    Assert-ControlledMavenJvmEnvironment -IsTargetedRun $false
} else {
    Write-Host '[WARN] TargetedRun が有効化されています。この実行は FULL_GATE として扱われません.'
    Assert-ControlledMavenJvmEnvironment -IsTargetedRun $true
}

Assert-CleanWorkingTree -RepoRoot $repoRoot -EvidenceDir $EvidenceDir

if (-not $dockerOk) {
    Write-Error 'CI full suiteにはDockerが必須です。Docker Desktopを起動して再実行してください.'
    exit 1
}
if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    Write-Error 'CI fast suiteにはNode.jsが必須です。Node.jsをPATHへ追加して再実行してください.'
    exit 1
}
if (-not $chromeOk) {
    Write-Error 'CI browser demo gateにはChromeが必須です。CHROME_BIN環境変数で実行ファイルを指定してください.'
    exit 1
}
if ([string]::IsNullOrWhiteSpace($bashExec)) {
    Write-Error 'CI backup integration gateにはBash（Git Bash可）が必須です.'
    exit 1
}
$missingTools = @()
if (-not $jqOk) {
    $missingTools += 'jq in Bash (release-job-test.sh tests the gh --jq expressions with a real jq)'
}
if (-not $opensslOk) {
    $missingTools += 'OpenSSL 3 in Bash (verify-delivery-test.sh signs and verifies with a throwaway key)'
}
if (-not $pwshOk) {
    $missingTools += 'PowerShell 7 pwsh in PATH (DeliveryToolScriptTest runs verify-delivery.ps1 on PowerShell 7)'
}
if ($missingTools.Count -gt 0) {
    foreach ($missingTool in $missingTools) {
        Write-Host ('Missing tool: ' + $missingTool)
    }
    Write-Error 'CI fast suite needs the missing tools above. Install them and run again.'
    exit 1
}

# ------------------------------------------------------------------------------
# 2. 証跡ディレクトリ初期化と Git HEAD 検証.
# ------------------------------------------------------------------------------
$startHeadSha = Get-StrictGitHead -RepoRoot $repoRoot
$prevEap = $ErrorActionPreference
try {
    $ErrorActionPreference = 'Continue'
    $startStatusLines = @(& git -C $repoRoot status --porcelain 2>&1)
    $startStatus = $startStatusLines -join "; "
} finally {
    $ErrorActionPreference = $prevEap
}

if ([string]::IsNullOrWhiteSpace($EvidenceDir)) {
    $timestamp = (Get-Date).ToString('yyyyMMdd-HHmmss')
    $shortHead = $startHeadSha.Substring(0, 8)
    $EvidenceDir = Join-Path $repoRoot "verification-evidence\gate-runs\$timestamp-$shortHead"
}

Assert-ValidEvidenceDir -RepoRoot $repoRoot -EvidenceDir $EvidenceDir

[System.IO.Directory]::CreateDirectory($EvidenceDir) | Out-Null

# 有効なMaven引数の決定と環境パラメータの受控管理.
$effectiveMavenArgs = @($MavenArgs)
if (-not $TargetedRun) {
    if (Test-Path env:MAVEN_ARGS) {
        $rawMArgs = $env:MAVEN_ARGS
        if (-not [string]::IsNullOrWhiteSpace($rawMArgs)) {
            $pArgs = [regex]::Matches($rawMArgs, '(?:"([^"]*)"|''([^'']*)''|(\S+))') | ForEach-Object {
                if ($_.Groups[1].Success) { $_.Groups[1].Value }
                elseif ($_.Groups[2].Success) { $_.Groups[2].Value }
                else { $_.Groups[3].Value }
            }
            foreach ($pa in $pArgs) {
                if ($effectiveMavenArgs -notcontains $pa) {
                    $effectiveMavenArgs += $pa
                }
            }
        }
        # 子プロセスへの二重適用・非制御注入を防ぐため環境変数をクリーン.
        Remove-Item env:MAVEN_ARGS -ErrorAction SilentlyContinue
    }
}
$redactedEffectiveMavenArgs = @($effectiveMavenArgs | ForEach-Object { Get-RedactedText $_ })
Write-Host ("有効なMaven引数: " + ($redactedEffectiveMavenArgs -join ' '))

$sessionStateFile = Join-Path $EvidenceDir 'session-state.json'
$sessionData = [ordered]@{
    sessionId          = Split-Path -Leaf $EvidenceDir
    gateType           = if ($TargetedRun) { 'TARGETED_NON_FULL_GATE' } else { 'FULL_GATE' }
    startHeadSha       = $startHeadSha
    startStatus        = $startStatus
    startTime          = (Get-Date).ToString('o')
    state              = 'RUNNING'
    completed          = $false
    commandArgs        = $MavenArgs
    effectiveMavenArgs = $redactedEffectiveMavenArgs
    mavenExecutable    = $mvn
    bashExecutable     = $bashExec
    pid                = $PID
    suites             = @()
}
Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

# ------------------------------------------------------------------------------
# 3. 初回 clean 前の既存 target 保全.
# ------------------------------------------------------------------------------
try {
    $preservedTarget = Preserve-InitialTarget -RepoRoot $repoRoot -EvidenceDir $EvidenceDir
    if ($preservedTarget.Preserved) {
        Write-Host "既存 target ディレクトリの保全完了 (件数: $($preservedTarget.Count))."
    }
} catch {
    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = "PRE_CLEAN_TARGET_PRESERVATION_FAILED: $($_.Exception.Message)"
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData
    Write-Error "CRITICAL: 初回 clean 前の target 保全に失敗しました。clean を中止します: $($_.Exception.Message)."
    exit 2
}

# ------------------------------------------------------------------------------
# 4. MySQL 必須実行集合の固定取得 (shard 1, 2, 3 の全量。件数はここに書かず、MySqlTestShardInventoryTest が照合する)
# ------------------------------------------------------------------------------
$mysqlExpectedClasses = Get-RequiredMysqlClasses -RepoRoot $repoRoot

# ------------------------------------------------------------------------------
# 5. Maven スイート定義と実行ループ.
# ------------------------------------------------------------------------------
$suites = @(
    @{ Id = 'fast-tests';        Name = 'fast tests (H2 / unit / MVC)'; Profile = '';                 ExpectedClasses = @() },
    @{ Id = 'mysql-tests';       Name = 'MySQL integration / Flyway';   Profile = 'mysql-tests';       ExpectedClasses = $mysqlExpectedClasses },
    @{ Id = 'performance-tests'; Name = 'performance regression';        Profile = 'performance-tests'; ExpectedClasses = @() },
    @{ Id = 'browser-tests';     Name = 'browser demo (real Chrome, T093)'; Profile = 'browser-tests'; ExpectedClasses = @() }
)

foreach ($suite in $suites) {
    Write-Host ''
    Write-Host ('=== ' + $suite.Name + ' ===.')

    $suiteDir = Join-Path $EvidenceDir $suite.Id
    if (-not (Test-Path -LiteralPath $suiteDir)) {
        [System.IO.Directory]::CreateDirectory($suiteDir) | Out-Null
    }
    $suiteLog = Join-Path $suiteDir "$($suite.Id).log"
    $suiteStateFile = Join-Path $suiteDir 'state.json'
    $suiteStartTime = (Get-Date).ToString('o')

    $suiteState = [ordered]@{
        suiteId   = $suite.Id
        name      = $suite.Name
        profile   = $suite.Profile
        state     = 'RUNNING'
        completed = $false
        startTime = $suiteStartTime
        pid       = $PID
    }
    Write-JsonStateFile -FilePath $suiteStateFile -Data $suiteState

    $suiteArgs = @('-B', 'clean', 'test')
    if (-not [string]::IsNullOrWhiteSpace($suite.Profile)) {
        $suiteArgs += ('-P' + $suite.Profile)
    }

    $suiteProcessError = $null
    $suiteStatus = 0
    $previousMavenErrorPreference = $ErrorActionPreference
    try {
        # PowerShell 5.1はnative stderrをErrorRecordにするため、この呼出し中だけContinueにして
        # stderrをTee-Objectへ流しつつ、native processのLASTEXITCODEとログを保持する。
        $ErrorActionPreference = 'Continue'
        $global:LASTEXITCODE = 0
        & $mvn @suiteArgs @effectiveMavenArgs 2>&1 | Tee-Object -FilePath $suiteLog -ErrorAction Stop
        $suiteStatus = $global:LASTEXITCODE
    } catch {
        $suiteStatus = if ($global:LASTEXITCODE -ne 0) { $global:LASTEXITCODE } else { 1 }
        $suiteProcessError = $_.Exception.Message
    } finally {
        $ErrorActionPreference = $previousMavenErrorPreference
    }

    # 統一終結処理: プロセス異常時も必ず既存成果物のアーカイブを試みる.
    $suiteArtifactsDir = Join-Path $suiteDir 'artifacts'
    $archiveError = $null
    try {
        $archiveResult = Archive-SuiteArtifacts `
            -RepoRoot $repoRoot `
            -SuiteId $suite.Id `
            -SuiteLogPath $suiteLog `
            -DestinationDir $suiteArtifactsDir
    } catch {
        $archiveError = $_.Exception.Message
    }

    if ($null -ne $archiveError) {
        $suiteState.state = 'FAIL'
        $suiteState.completed = $true
        $suiteState['failureReasons'] = @("ARCHIVE_INTEGRITY_FAILURE: $archiveError")
        if ($null -ne $suiteProcessError) {
            $suiteState['processError'] = $suiteProcessError
        }
        $suiteState['exitCode'] = if ($suiteStatus -ne 0) { $suiteStatus } else { 2 }
        $suiteState['endTime'] = (Get-Date).ToString('o')
        Write-JsonStateFile -FilePath $suiteStateFile -Data $suiteState

        $sessionData.state = 'FAIL'
        $sessionData.completed = $true
        $sessionData['failureReason'] = "ARCHIVE_INTEGRITY_FAILURE in $($suite.Id): $archiveError"
        $sessionData['endTime'] = (Get-Date).ToString('o')
        Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

        Write-Host "CRITICAL: アーカイブ処理が失敗しました ($archiveError)。証跡保全のため後続 clean は厳格に禁止されます."
        exit 2
    }

    $evalParams = @{
        SuiteId         = $suite.Id
        ProcessExitCode = $suiteStatus
        ArtifactsDir    = $suiteArtifactsDir
        ExpectedClasses = $suite.ExpectedClasses
    }
    $eval = Evaluate-MavenSurefireArtifacts @evalParams

    $failureReasons = @()
    if ($null -ne $suiteProcessError) {
        $failureReasons += "PROCESS_EXECUTION_EXCEPTION: $suiteProcessError"
    }
    if (-not $eval.Pass) {
        $failureReasons += $eval.Reasons
    }

    if ($failureReasons.Count -gt 0) {
        $suiteState.state = 'FAIL'
        $suiteState.completed = $true
        $suiteState['failureReasons'] = $failureReasons
        $suiteState['tests'] = $eval.Tests
        $suiteState['failures'] = $eval.Failures
        $suiteState['errors'] = $eval.Errors
        $suiteState['skipped'] = $eval.Skipped
        $suiteState['dumpsCount'] = $eval.DumpsCount
        $suiteState['exitCode'] = $suiteStatus
        $suiteState['endTime'] = (Get-Date).ToString('o')
        Write-JsonStateFile -FilePath $suiteStateFile -Data $suiteState

        $sessionData.state = 'FAIL'
        $sessionData.completed = $true
        $sessionData['failureReason'] = "Suite $($suite.Id) failed conjunctive evaluation"
        $sessionData['endTime'] = (Get-Date).ToString('o')
        Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

        Write-Host "Maven build/test failed or conjunctive pass criteria violated in $($suite.Name):."
        $failureReasons | ForEach-Object { Write-Host "  - $_" }
        if ($suiteStatus -ne 0) {
            exit $suiteStatus
        }
        exit 1
    }

    $suiteState.state = 'PASS'
    $suiteState.completed = $true
    $suiteState['tests'] = $eval.Tests
    $suiteState['failures'] = 0
    $suiteState['errors'] = 0
    $suiteState['skipped'] = 0
    $suiteState['dumpsCount'] = 0
    $suiteState['exitCode'] = 0
    $suiteState['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $suiteStateFile -Data $suiteState

    Write-Host "Suite $($suite.Name) PASS (tests=$($eval.Tests), zero failures/errors/skips, zero dumps)."
}

# ------------------------------------------------------------------------------
# 6. HFP-03: backup unit suite
# ------------------------------------------------------------------------------
Write-Host ''
Write-Host '=== HFP-03: backup unit suite ===.'
$unitSuiteId = 'backup-unit'
$unitDir = Join-Path $EvidenceDir $unitSuiteId
if (-not (Test-Path -LiteralPath $unitDir)) { [System.IO.Directory]::CreateDirectory($unitDir) | Out-Null }
$unitLog = Join-Path $unitDir "$unitSuiteId.log"
[System.IO.File]::WriteAllText($unitLog, '', [System.Text.Encoding]::UTF8)
$unitStateFile = Join-Path $unitDir 'state.json'

$unitState = [ordered]@{
    suiteId   = $unitSuiteId
    state     = 'RUNNING'
    completed = $false
    startTime = (Get-Date).ToString('o')
    pid       = $PID
}
Write-JsonStateFile -FilePath $unitStateFile -Data $unitState

# FULL_GATE の場合、TEST_FILTER 環境変数を厳格にクリア.
if (-not $TargetedRun) {
    if (Test-Path env:TEST_FILTER) {
        Remove-Item env:TEST_FILTER -ErrorAction SilentlyContinue
    }
    $env:TEST_FILTER = ''
}

$expectedUnitGroups = Get-ExpectedBackupUnitGroups -RepoRoot $repoRoot
$unitProcessError = $null
$unitStatus = 0
try {
    & $bashExec ops/backup/tests/run-unit-tests.sh 2>&1 | Tee-Object -FilePath $unitLog
    $unitStatus = $LASTEXITCODE
    if ($unitStatus -ne 0 -and $null -eq $unitProcessError -and (Test-Path -LiteralPath $unitLog)) {
        $logLines = [System.IO.File]::ReadAllLines($unitLog, [System.Text.Encoding]::UTF8)
        $crashLine = ($logLines | Where-Object { $_ -match '(?i)CRASH|FATAL|EXCEPTION' } | Select-Object -First 1)
        if (-not [string]::IsNullOrWhiteSpace($crashLine)) {
            $unitProcessError = $crashLine.Trim()
        }
    }
} catch {
    $unitStatus = if ($LASTEXITCODE -ne 0) { $LASTEXITCODE } else { 1 }
    $unitProcessError = $_.Exception.Message
}

$unitEval = Evaluate-BashUnitOutput -ProcessExitCode $unitStatus -LogPath $unitLog -ExpectedGroups $expectedUnitGroups -ProcessError $unitProcessError
if ($unitEval.Pass) {
    Write-Host 'backup unit suite: SUCCESS.'
    $unitState.state = 'PASS'
    $unitState.completed = $true
    $unitState['exitCode'] = 0
    $unitState['groupsCount'] = $expectedUnitGroups.Count
    $unitState['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $unitStateFile -Data $unitState
} else {
    Write-Host 'backup unit suite: FAIL.'
    $unitState.state = 'FAIL'
    $unitState.completed = $true
    $unitState['failureReasons'] = $unitEval.Reasons
    if (-not [string]::IsNullOrWhiteSpace($unitProcessError)) {
        $unitState['processError'] = $unitProcessError
    }
    $unitState['exitCode'] = $unitStatus
    $unitState['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $unitStateFile -Data $unitState

    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = if (-not [string]::IsNullOrWhiteSpace($unitProcessError)) {
        "backup unit suite execution error: $unitProcessError"
    } else {
        'backup unit suite failed'
    }
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

    $unitEval.Reasons | ForEach-Object { Write-Error "  - $_" }
    exit 1
}

# ------------------------------------------------------------------------------
# 7. HFP-03-011: backup integration suite（実 MySQL PITR）.
# ------------------------------------------------------------------------------
Write-Host ''
Write-Host '=== HFP-03-011: backup integration suite（実 MySQL PITR） ===.'
$intSuiteId = 'backup-integration'
$intDir = Join-Path $EvidenceDir $intSuiteId
if (-not (Test-Path -LiteralPath $intDir)) { [System.IO.Directory]::CreateDirectory($intDir) | Out-Null }
$intLog = Join-Path $intDir "$intSuiteId.log"
$intStateFile = Join-Path $intDir 'state.json'

# EvidenceDir 外の完全独立な私有作業親ディレクトリ・子作業ディレクトリを決定.
$pitrContext = New-ControlledPitrWorkDir `
    -RepoRoot $repoRoot `
    -EvidenceDir $EvidenceDir `
    -CustomPitrWorkDir $CustomPitrWorkDir

$pitrParentDir = $pitrContext.ParentDir
$pitrWorkDir   = $pitrContext.WorkDir
$pitrRunToken  = $pitrContext.RunToken

$env:INTEGRATION_WORK_DIR = $pitrWorkDir

# 実行直前に親ディレクトリ帰属・runToken一致および非ReparsePointを再検証 (衝突・他プロセス占有検知).
Assert-PitrWorkDirAttribution -ParentDir $pitrParentDir -WorkDir $pitrWorkDir -RepoRoot $repoRoot -ExpectedRunToken $pitrRunToken

$intState = [ordered]@{
    suiteId              = $intSuiteId
    state                = 'RUNNING'
    completed            = $false
    startTime            = (Get-Date).ToString('o')
    integrationParentDir = $pitrParentDir
    integrationWorkDir   = $pitrWorkDir
    pid                  = $PID
}
Write-JsonStateFile -FilePath $intStateFile -Data $intState

$intProcessError = $null
$integrationStatus = 0
try {
    & $bashExec ops/backup/tests/run-integration.sh 2>&1 | Tee-Object -FilePath $intLog
    $integrationStatus = $LASTEXITCODE
} catch {
    $integrationStatus = if ($LASTEXITCODE -ne 0) { $LASTEXITCODE } else { 1 }
    $intProcessError = $_.Exception.Message
}

$intArtifactsDir = Join-Path $intDir 'artifacts'
if (-not (Test-Path -LiteralPath $intArtifactsDir)) {
    [System.IO.Directory]::CreateDirectory($intArtifactsDir) | Out-Null
}

$archiveError = $null
try {
    # 成果物アーカイブ直前にも親ディレクトリの所有権・帰属・runTokenを厳格に再検証（現場保全）.
    Assert-PitrWorkDirAttribution -ParentDir $pitrParentDir -WorkDir $pitrWorkDir -RepoRoot $repoRoot -ExpectedRunToken $pitrRunToken

    $srcEvidenceDir = Join-Path $pitrWorkDir 'evidence'
    if (Test-Path -LiteralPath $srcEvidenceDir) {
        Get-ChildItem -LiteralPath $srcEvidenceDir -File -ErrorAction Stop | ForEach-Object {
            $destItem = Join-Path $intArtifactsDir $_.Name
            Copy-Item -LiteralPath $_.FullName -Destination $destItem -Force -ErrorAction Stop
            $srcH = Get-Sha256Hex -FilePath $_.FullName
            $dstH = Get-Sha256Hex -FilePath $destItem
            if ($srcH -ne $dstH) {
                throw "FATAL: PITR証跡コピー時のハッシュ不一致: '$($_.Name)'."
            }
        }
    }

    # runner ログを証跡ディレクトリへコピー (存在時)
    if (Test-Path -LiteralPath $intLog) {
        $runnerLogDest = Join-Path $intArtifactsDir 'runner-integration.log'
        Copy-Item -LiteralPath $intLog -Destination $runnerLogDest -Force -ErrorAction Stop
        $srcLogHash = Get-Sha256Hex -FilePath $intLog
        $dstLogHash = Get-Sha256Hex -FilePath $runnerLogDest
        if ($srcLogHash -ne $dstLogHash) {
            throw "FATAL: runner-integration.log コピー時のハッシュ不一致."
        }
    } else {
        throw "FATAL: backup-integration の runner ログが存在しません: '$intLog'."
    }

    # 全アーカイブファイルの sha256sum.txt を追加作成.
    $allIntFiles = @(Get-ChildItem -LiteralPath $intArtifactsDir -File -ErrorAction Stop | Where-Object { $_.Name -ne 'sha256sum.txt' })
    $fullShaLines = @()
    foreach ($f in ($allIntFiles | Sort-Object -Property Name)) {
        $h = Get-Sha256Hex -FilePath $f.FullName
        $fullShaLines += "$h  $($f.Name)"
    }
    [System.IO.File]::WriteAllLines((Join-Path $intArtifactsDir 'sha256sum.txt'), $fullShaLines, $script:Utf8NoBom)
} catch {
    $archiveError = $_.Exception.Message
}

if ($null -ne $archiveError) {
    $intState.state = 'FAIL'
    $intState.completed = $true
    $intState['failureReasons'] = @("ARCHIVE_INTEGRITY_FAILURE: $archiveError")
    if ($null -ne $intProcessError) {
        $intState['processError'] = $intProcessError
    }
    $intState['exitCode'] = if ($integrationStatus -ne 0) { $integrationStatus } else { 2 }
    $intState['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $intStateFile -Data $intState

    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = "ARCHIVE_INTEGRITY_FAILURE in backup-integration: $archiveError"
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

    Write-Host "CRITICAL: PITRアーカイブ処理が失敗しました ($archiveError)."
    exit 2
}

$intEval = Evaluate-BackupIntegrationEvidenceDir -ProcessExitCode $integrationStatus -EvidenceDir $intArtifactsDir
$intFailureReasons = @()
if ($null -ne $intProcessError) {
    $intFailureReasons += "PROCESS_EXECUTION_EXCEPTION: $intProcessError"
}
if (-not $intEval.Pass) {
    $intFailureReasons += $intEval.Reasons
}

if ($intFailureReasons.Count -gt 0) {
    Write-Host 'integration suite: FAIL.'
    $intState.state = 'FAIL'
    $intState.completed = $true
    $intState['failureReasons'] = $intFailureReasons
    $intState['exitCode'] = $integrationStatus
    $intState['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $intStateFile -Data $intState

    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = 'backup integration suite failed'
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

    $intFailureReasons | ForEach-Object { Write-Host "  - $_" }
    exit 1
}

Write-Host 'integration suite: SUCCESS.'
$intState.state = 'PASS'
$intState.completed = $true
$intState['exitCode'] = 0
$intState['endTime'] = (Get-Date).ToString('o')
Write-JsonStateFile -FilePath $intStateFile -Data $intState

# ------------------------------------------------------------------------------
# 8. 交付ツリーの秘密情報スキャン.
# ------------------------------------------------------------------------------
try {
    Scan-EvidenceDirectoryForSecrets -EvidenceDir $EvidenceDir
} catch {
    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = "SECRET_LEAK_IN_DELIVERY_TREE: $($_.Exception.Message)"
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData
    Write-Error $_.Exception.Message
    exit 1
}

# ------------------------------------------------------------------------------
# 9. 終了時 Git HEAD SHA & 作業ツリー整合性検証.
# ------------------------------------------------------------------------------
$endHeadSha = Get-StrictGitHead -RepoRoot $repoRoot
if ($endHeadSha -ne $startHeadSha) {
    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = "HEAD_CHANGED_DURING_EXECUTION (start=$startHeadSha, end=$endHeadSha)"
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData
    Write-Error "FATAL: 実行中に Git HEAD SHA が変化しました ($startHeadSha -> $endHeadSha)。ゲートは拒否されます."
    exit 1
}

try {
    Assert-CleanWorkingTree -RepoRoot $repoRoot -EvidenceDir $EvidenceDir
} catch {
    $sessionData.state = 'FAIL'
    $sessionData.completed = $true
    $sessionData['failureReason'] = "WORKING_TREE_MUTATED_DURING_EXECUTION: $($_.Exception.Message)"
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData
    Write-Error "FATAL: 実行中に作業ツリーのソース・設定が変更されました: $($_.Exception.Message)."
    exit 1
}

# ------------------------------------------------------------------------------
# 10. 最終合取判定記録.
# ------------------------------------------------------------------------------
if ($TargetedRun) {
    $sessionData.state = 'TARGETED_PASS_NOT_FULL_GATE'
    $sessionData.completed = $true
    $sessionData['endHeadSha'] = $endHeadSha
    $sessionData['endTime'] = (Get-Date).ToString('o')
    Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData
    Write-Host ''
    Write-Host "=== TARGETED RUN PASS (非FULL_GATE): 証跡保管先 -> $EvidenceDir ==="
    exit 0
}

$sessionData.state = 'PASS'
$sessionData.completed = $true
$sessionData['endHeadSha'] = $endHeadSha
$sessionData['endTime'] = (Get-Date).ToString('o')
Write-JsonStateFile -FilePath $sessionStateFile -Data $sessionData

Write-Host ''
Write-Host "=== 全CIゲート合取判定PASS: 証跡保管先 -> $EvidenceDir ==="
exit 0
