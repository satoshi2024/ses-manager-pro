#Requires -Version 5.1
# Static validation of the prod ECS task definition - no AWS API calls.
#
#   -Mode Template (default): checks infra/ecs/task-definition.prod.json, the repository template whose values
#     are placeholders (images @sha256:IMAGE_DIGEST / @sha256:CLAMAV_IMAGE_DIGEST, fs-PLACEHOLDER,
#     fsap-*PLACEHOLDER, *_PLACEHOLDER). That template is the OIDC login mode; check the LOCAL login mode template with
#     -TaskDefinitionPath infra/ecs/task-definition.prod.local-login.json. The rules follow LOGIN_MODE in the definition.
#   -Mode Actual: checks a definition with real values (the JSON you register, or the output of
#     `aws ecs describe-task-definition`). No placeholder may remain, every image must be pinned by a registry
#     digest and the EFS IDs must be real.
#     -Phase Initial (default): the first start in bootstrap mode (deploy-runbook sections 4 and 4.2).
#     -Phase Steady -Scheduler Enabled|Disabled: the start that ends bootstrap (deploy-runbook section 5.5) and
#       every later start. -Scheduler is the expected APP_SCHEDULING_ENABLED: Disabled until the scheduler conditions
#       of section 4 are met (no sign-off by a person is one of them) and for the drain revision of a release
#       (section 2), Enabled for the normal state.
#   The bootstrap reopen of deploy-runbook section 5.7 is not covered.
#
# The task holds exactly two containers, the app (ses-manager) and the ClamAV sidecar (clamav), and the app
# mounts the uploads volume read-write and the NF07 trust volume (privacy-trust) read-only. The app writes under
# UPLOAD_BASE_PATH=/app/uploads/current, a symlink on the uploads volume (checked here by value only).
#
# Evidence goes to -EvidenceRoot, by default a new directory under the system temp directory (never inside the
# repository). The evidence names settings and states what was expected; it never copies a setting's value.
# The inline negative self-test starts a child process with the same PowerShell that runs this script, so it
# also works under Windows PowerShell 5.1 without pwsh.
param(
  [ValidateSet('Template', 'Actual')][string]$Mode = 'Template',
  [ValidateSet('Initial', 'Steady')][string]$Phase = 'Initial',
  [ValidateSet('Enabled', 'Disabled')][string]$Scheduler,
  [string]$EvidenceRoot = '',
  [string]$TaskDefinitionPath = '',
  [switch]$EfsNegativeSelfTestOnly,
  [switch]$SkipInlineNegativeSelfTest
)

$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '..\task-definition.prod.json')).Path
$TdPath = if ($TaskDefinitionPath) { (Resolve-Path $TaskDefinitionPath).Path } else { $TemplatePath }
$gitSha = 'unknown'
try {
  $sha = git -C $RepoRoot rev-parse HEAD 2>$null
  if ($LASTEXITCODE -eq 0 -and $sha) { $gitSha = ([string]$sha).Trim() }
} catch { }
if (-not $EvidenceRoot) {
  $stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
  $EvidenceRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("ses-task-definition-validation-$stamp-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
}
if ($Mode -eq 'Template' -and $Phase -ne 'Initial') {
  throw 'Template mode checks the first-start template only; use -Mode Actual -Phase Steady for the start of deploy-runbook section 5.5'
}
if ($Phase -eq 'Steady' -and -not $Scheduler) {
  throw '-Phase Steady needs -Scheduler Enabled or -Scheduler Disabled: the expected APP_SCHEDULING_ENABLED (deploy-runbook sections 2 and 4)'
}
if ($Phase -eq 'Initial' -and $Scheduler -and $Scheduler -ne 'Disabled') {
  throw 'the first start always runs with the scheduler disabled (deploy-runbook 4); drop -Scheduler or use Disabled'
}
$ExpectedScheduler = if ($Phase -eq 'Initial') { 'Disabled' } else { $Scheduler }

$AppContainer = 'ses-manager'
$ScannerContainer = 'clamav'
$TrustVolume = 'privacy-trust'

function Read-Json([string]$path) {
  # PowerShell 7 turns ISO-8601 strings into DateTime and drops the offset; keep them as strings where possible.
  $raw = Get-Content $path -Raw
  if ((Get-Command ConvertFrom-Json).Parameters.ContainsKey('DateKind')) { return ($raw | ConvertFrom-Json -DateKind String) }
  return ($raw | ConvertFrom-Json)
}

# Start-Process joins an argument array with spaces without quoting it, so a path with a space would be split.
# Quote each argument by the Windows command-line rules and pass one string instead.
function ConvertTo-CommandLine([string[]]$arguments) {
  $quoted = foreach ($a in $arguments) {
    if ($a -ne '' -and $a -notmatch '[\s"]') { $a; continue }
    $s = [regex]::Replace($a, '(\\*)"', [System.Text.RegularExpressions.MatchEvaluator]{ param($m) ($m.Groups[1].Value * 2) + '\"' })
    $s = [regex]::Replace($s, '(\\+)$', [System.Text.RegularExpressions.MatchEvaluator]{ param($m) $m.Groups[1].Value * 2 })
    '"' + $s + '"'
  }
  $quoted -join ' '
}

function Assert-EfsRootDirectoryRule([string]$volumeName, [object]$efsCfg) {
  $lines = New-Object System.Collections.Generic.List[string]
  $ap = $efsCfg.authorizationConfig.accessPointId
  $rd = $efsCfg.rootDirectory
  $hasAp = ($null -ne $ap -and [string]$ap -ne '')
  if ($hasAp) {
    if ($null -eq $rd -or [string]$rd -eq '' -or [string]$rd -eq '/') {
      $lines.Add("PASS volume $volumeName has an accessPointId and rootDirectory is absent or /")
    } else {
      # Always throw - never suppress. Fail-closed for ECS Access Point rule.
      throw "invalid EFS rootDirectory with accessPointId (volume $volumeName): rootDirectory must be absent or / when an access point is set"
    }
  } else {
    $lines.Add("INFO volume $volumeName has no accessPointId - rootDirectory rules not applied")
  }
  return $lines
}

function Invoke-NegativeEfsSelfTest([string]$OutEvidenceRoot) {
  New-Item -ItemType Directory -Force -Path $OutEvidenceRoot | Out-Null
  $utf8 = New-Object System.Text.UTF8Encoding $false
  $tmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("ses-efs-neg-" + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
  try {
    # The repository template with an illegal rootDirectory on the uploads volume: everything before the EFS
    # rule passes, so the child must stop exactly at the rule.
    $bad = Read-Json $TemplatePath
    $uploadsCfg = ($bad.volumes | Where-Object { $_.name -eq 'uploads' }).efsVolumeConfiguration
    $uploadsCfg | Add-Member -NotePropertyName rootDirectory -NotePropertyValue '/ses-manager/uploads' -Force
    $tmpTd = Join-Path $tmpDir 'task-definition.bad.json'
    [System.IO.File]::WriteAllText($tmpTd, ($bad | ConvertTo-Json -Depth 32), $utf8)

    $outFile = Join-Path $tmpDir 'child-out.txt'
    $errFile = Join-Path $tmpDir 'child-err.txt'
    $self = (Get-Process -Id $PID).Path
    $arguments = @('-NoProfile')
    if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
    $arguments += @('-File', $PSCommandPath, '-TaskDefinitionPath', $tmpTd, '-EvidenceRoot', (Join-Path $tmpDir 'child-ev'), '-SkipInlineNegativeSelfTest')
    $p = Start-Process -FilePath $self -ArgumentList (ConvertTo-CommandLine $arguments) -Wait -PassThru -NoNewWindow `
      -RedirectStandardOutput $outFile -RedirectStandardError $errFile
    $validatorExit = $p.ExitCode
    $childOut = ''
    if (Test-Path $outFile) { $childOut += [System.IO.File]::ReadAllText($outFile) }
    if (Test-Path $errFile) { $childOut += "`n" + [System.IO.File]::ReadAllText($errFile) }

    $rejectionObserved = ($validatorExit -ne 0)
    $msgMatch = ($childOut -match 'invalid EFS rootDirectory with accessPointId')
    $accepted = ($childOut -match 'task-definition static validation PASS')

    $neg = New-Object System.Collections.Generic.List[string]
    $neg.Add("validatorExit=$validatorExit")
    $neg.Add("rejectionObserved=$rejectionObserved")
    $neg.Add("exceptionMessageMatch=$msgMatch")
    $neg.Add('--- child output ---')
    $neg.Add($childOut.Trim())

    if ($accepted -or (-not $rejectionObserved) -or (-not $msgMatch)) {
      [System.IO.File]::WriteAllText((Join-Path $OutEvidenceRoot 'efs-validation-negative.txt'), ($neg -join "`n"), $utf8)
      throw "EFS negative gate FAIL-CLOSED: illegal rootDirectory accepted or exception missing (exit=$validatorExit match=$msgMatch)"
    }

    $neg.Insert(0, 'PASS negative: uploads rootDirectory rejected (subprocess exit non-0 + invalid EFS rootDirectory)')
    [System.IO.File]::WriteAllText((Join-Path $OutEvidenceRoot 'efs-validation-negative.txt'), ($neg -join "`n"), $utf8)
    return @{
      validatorExit = $validatorExit
      rejectionObserved = $rejectionObserved
      childOut = $childOut
      exceptionMessage = ([regex]::Match($childOut, 'invalid EFS rootDirectory with accessPointId[^\r\n]*')).Value
    }
  } finally {
    Remove-Item $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
  }
}

if ($EfsNegativeSelfTestOnly) {
  $result = Invoke-NegativeEfsSelfTest -OutEvidenceRoot $EvidenceRoot
  Write-Host "EFS negative self-test PASS (child validatorExit=$($result.validatorExit))"
  exit 0
}

New-Item -ItemType Directory -Force -Path $EvidenceRoot | Out-Null

$doc = Read-Json $TdPath
# `aws ecs describe-task-definition` wraps the definition in "taskDefinition".
$td = if ($doc.PSObject.Properties.Name -contains 'taskDefinition') { $doc.taskDefinition } else { $doc }
$lines = New-Object System.Collections.Generic.List[string]
function Ok([string]$m) { $script:lines.Add("PASS $m") }
function Info([string]$m) { $script:lines.Add("INFO $m") }
function Fail([string]$m) { $script:lines.Add("FAIL $m"); throw $m }
$utf8 = New-Object System.Text.UTF8Encoding $false
$evidenceFile = Join-Path $EvidenceRoot 'task-definition-validation.txt'
$lines.Add("INFO mode=$Mode phase=$Phase expectedScheduler=$ExpectedScheduler file=$([System.IO.Path]::GetFileName($TdPath)) repositoryHead=$gitSha checkedAtUtc=$((Get-Date).ToUniversalTime().ToString('o'))")

try {
if ($td.networkMode -ne 'awsvpc') { Fail 'networkMode!=awsvpc' } else { Ok 'networkMode=awsvpc' }
if ($td.requiresCompatibilities -notcontains 'FARGATE') { Fail 'missing FARGATE' } else { Ok 'FARGATE' }

# Task size: app 1024 CPU / 2048 MiB + ClamAV sidecar 1024 / 4096 (deploy-runbook section 1.6 item 6). The template keeps these
# values; a definition with real values may use any combination that Fargate (Linux) offers (AWS document fargate-tasks-services,
# read on 2026-11-29), written in CPU units and MiB like the template.
function Test-FargateSize([string]$cpuText, [string]$memoryText) {
  if ($cpuText -notmatch '^[0-9]{1,6}\z' -or $memoryText -notmatch '^[0-9]{1,6}\z') { return $false }
  $memory = [int]$memoryText
  switch ([int]$cpuText) {
    256 { return (@(512, 1024, 2048) -contains $memory) }
    512 { return ($memory -ge 1024 -and $memory -le 4096 -and $memory % 1024 -eq 0) }
    1024 { return ($memory -ge 2048 -and $memory -le 8192 -and $memory % 1024 -eq 0) }
    2048 { return ($memory -ge 4096 -and $memory -le 16384 -and $memory % 1024 -eq 0) }
    4096 { return ($memory -ge 8192 -and $memory -le 30720 -and $memory % 1024 -eq 0) }
    8192 { return ($memory -ge 16384 -and $memory -le 61440 -and $memory % 4096 -eq 0) }
    16384 { return ($memory -ge 32768 -and $memory -le 122880 -and $memory % 8192 -eq 0) }
    32768 { return (@(61440, 122880, 249856) -contains $memory) }
  }
  return $false
}
if ($Mode -eq 'Template') {
  if ([string]$td.cpu -ne '2048' -or [string]$td.memory -ne '6144') { Fail 'task cpu/memory must be the template values 2048/6144 (change the template and this check together)' }
} elseif (-not (Test-FargateSize ([string]$td.cpu) ([string]$td.memory))) {
  Fail 'task cpu/memory must be a Fargate combination, in CPU units and MiB (1024: 2048-8192, 2048: 4096-16384, 4096: 8192-30720 in steps of 1024; 8192: 16384-61440 in steps of 4096; 16384: 32768-122880 in steps of 8192; 32768: 61440, 122880 or 249856)'
}
Ok "task cpu/memory $($td.cpu)/$($td.memory)"

# Containers: exactly the app and the ClamAV sidecar.
$containerNames = @($td.containerDefinitions | ForEach-Object { [string]$_.name })
$unexpected = @($containerNames | Where-Object { $_ -ne $AppContainer -and $_ -ne $ScannerContainer })
if ($unexpected.Count -gt 0) { Fail ('unexpected container: ' + ($unexpected -join ',') + ' (this validator knows ses-manager and clamav only)') }
foreach ($name in @($AppContainer, $ScannerContainer)) {
  if (@($containerNames | Where-Object { $_ -eq $name }).Count -ne 1) { Fail "container $name must appear exactly once" }
}
$c = @($td.containerDefinitions | Where-Object { $_.name -eq $AppContainer })[0]
$scanner = @($td.containerDefinitions | Where-Object { $_.name -eq $ScannerContainer })[0]
Ok 'containers ses-manager and clamav, nothing else'

# ECS API and Fargate limits (ENT-AWS-P01): RegisterTaskDefinition refuses the definition when a value is outside them, or
# the field does not exist on Fargate. Ranges from the AWS documents API_HealthCheck, API_ContainerDefinition,
# API_ContainerRestartPolicy, API_EphemeralStorage, API_LinuxParameters, API_KernelCapabilities and fargate-tasks-services,
# read on 2026-11-29. An absent value takes the ECS default.
function Assert-EcsRange([string]$what, [object]$owner, [string]$field, [long]$min, [long]$max) {
  $value = $owner.$field
  if ($null -eq $value) { return }
  if (-not ($value -is [int] -or $value -is [long]) -or $value -lt $min -or $value -gt $max) {
    Fail "$what $field must be a whole number from $min to $max; anything else is refused by ECS"
  }
}
# describe-task-definition fills in false, empty strings and empty lists; 0 is a given value (maxSwap, swappiness).
function Test-Given([object]$value) {
  if ($null -eq $value) { return $false }
  if ($value -is [bool]) { return $value }
  if ($value -is [string]) { return ($value -ne '') }
  if ($value -is [System.Collections.ICollection]) { return ($value.Count -gt 0) }
  return $true
}
foreach ($cd in @($c, $scanner)) {
  $name = [string]$cd.name
  if ($null -ne $cd.healthCheck) {
    Assert-EcsRange "$name healthCheck" $cd.healthCheck 'startPeriod' 0 300
    Assert-EcsRange "$name healthCheck" $cd.healthCheck 'interval' 5 300
    Assert-EcsRange "$name healthCheck" $cd.healthCheck 'timeout' 2 60
    Assert-EcsRange "$name healthCheck" $cd.healthCheck 'retries' 1 10
    if (@('CMD', 'CMD-SHELL') -cnotcontains [string](@($cd.healthCheck.command)[0])) { Fail "$name healthCheck command must start with CMD or CMD-SHELL" }
  }
  Assert-EcsRange $name $cd 'stopTimeout' 2 120
  Assert-EcsRange $name $cd 'startTimeout' 2 120
  if ($null -ne $cd.restartPolicy) { Assert-EcsRange "$name restartPolicy" $cd.restartPolicy 'restartAttemptPeriod' 60 1800 }
  foreach ($field in @('privileged', 'disableNetworking', 'dnsSearchDomains', 'dnsServers', 'dockerSecurityOptions', 'extraHosts', 'links', 'hostname', 'resourceRequirements')) {
    if (Test-Given $cd.$field) { Fail "not supported on Fargate: $name $field" }
  }
  foreach ($field in @('sharedMemorySize', 'devices', 'maxSwap', 'swappiness')) {
    if (Test-Given $cd.linuxParameters.$field) { Fail "not supported on Fargate: $name linuxParameters.$field" }
  }
  $addedCapabilities = @($cd.linuxParameters.capabilities.add | Where-Object { $_ -and $_ -cne 'SYS_PTRACE' })
  if ($addedCapabilities.Count -gt 0) { Fail "not supported on Fargate: $name linuxParameters.capabilities.add $($addedCapabilities -join ',')" }
  # Not a Fargate limit (Linux tasks on Fargate take tmpfs since 2026-01-06) but the choice of this product: the writable paths are
  # bind volumes on the ephemeral storage, and a tmpfs would use memory instead. WRITABLE_VOLUMES in the template keeps it as the
  # fallback if the owner of the bind volumes turned out not to hold on real Fargate; then change the template and this check together.
  if (Test-Given $cd.linuxParameters.tmpfs) { Fail "$name must not use linuxParameters.tmpfs: this product mounts bind volumes (a tmpfs uses memory)" }
  # The app must start and stay up without clamd (clamav is not essential), and clamd does not need the app.
  if (Test-Given $cd.dependsOn) { Fail "$name must not use dependsOn: the app starts without waiting for clamav, and a dependency that is not met in time stops the whole task" }
}
foreach ($field in @('ipcMode', 'pidMode', 'placementConstraints')) {
  if (Test-Given $td.$field) { Fail "task $field must not be set: Fargate does not support ipcMode and placementConstraints, and pidMode would show the processes of the app to the sidecar" }
}
if ($null -ne $td.ephemeralStorage) {
  if ($null -eq $td.ephemeralStorage.sizeInGiB) { Fail 'ephemeralStorage needs sizeInGiB (required by ECS)' }
  Assert-EcsRange 'ephemeralStorage' $td.ephemeralStorage 'sizeInGiB' 21 200
}
# The ClamAV base image exists for linux/amd64 only, and the app image is built for it; on ARM64 the image pull fails.
if (((Test-Given $td.runtimePlatform.cpuArchitecture) -and [string]$td.runtimePlatform.cpuArchitecture -cne 'X86_64') -or
    ((Test-Given $td.runtimePlatform.operatingSystemFamily) -and [string]$td.runtimePlatform.operatingSystemFamily -cne 'LINUX')) {
  Fail 'runtimePlatform must be LINUX on X86_64 (or absent): the images are built for linux/amd64 only'
}
foreach ($v in @($td.volumes)) {
  if (Test-Given $v.host.sourcePath) { Fail "not supported on Fargate: volume $($v.name) host.sourcePath" }
  if (Test-Given $v.dockerVolumeConfiguration) { Fail "not supported on Fargate: volume $($v.name) dockerVolumeConfiguration" }
}
Ok 'health check, stopTimeout, startTimeout, restartPolicy and ephemeralStorage within the ECS limits; no field that Fargate does not support; no tmpfs, no dependsOn'

if (-not $c.essential) { Fail 'essential' } else { Ok 'essential=true' }
if (-not $c.readonlyRootFilesystem) { Fail 'readonlyRootFilesystem' } else { Ok 'readonlyRootFilesystem=true' }
if (-not $c.linuxParameters.initProcessEnabled) { Fail 'initProcessEnabled' } else { Ok 'initProcessEnabled=true' }
if ($c.portMappings[0].containerPort -ne 8080) { Fail 'port' } else { Ok 'port 8080' }
# A container hard limit keeps the JVM (MaxRAMPercentage=75) from sizing itself to the whole task.
# The sizes may grow with the task; the minimums are the app size of the template and what ClamAV documents as its minimum (3 GiB).
if ($Mode -eq 'Template' -and ([string]$c.cpu -ne '1024' -or [string]$c.memory -ne '2048')) { Fail 'ses-manager container cpu/memory must be 1024/2048 (hard limit)' }
if ($Mode -eq 'Template' -and ([string]$scanner.cpu -ne '1024' -or [string]$scanner.memory -ne '4096')) { Fail 'clamav container cpu/memory must be 1024/4096 (hard limit)' }
foreach ($size in @(@($c, 256, 2048), @($scanner, 256, 3072))) {
  $cd = $size[0]
  if (-not ($cd.cpu -is [int] -or $cd.cpu -is [long]) -or $cd.cpu -lt $size[1]) { Fail "$($cd.name) needs a container cpu of at least $($size[1]) (a whole number of CPU units)" }
  if (-not ($cd.memory -is [int] -or $cd.memory -is [long]) -or $cd.memory -lt $size[2]) { Fail "$($cd.name) needs a container memory hard limit of at least $($size[2]) (a whole number of MiB)" }
}
Ok "container cpu/memory (hard limits): ses-manager $($c.cpu)/$($c.memory), clamav $($scanner.cpu)/$($scanner.memory)"
foreach ($cd in @($c, $scanner)) {
  if (@($cd.environmentFiles).Count -gt 0 -and $null -ne $cd.environmentFiles) { Fail "$($cd.name) must not use environmentFiles: their settings could not be checked here" }
}
foreach ($field in @('command', 'entryPoint')) {
  if (@($c.$field).Count -gt 0 -and $null -ne $c.$field) { Fail "ses-manager must keep the image $field (an override can pass Spring arguments such as --app.scheduling.enabled=true past this validator)" }
}
foreach ($cd in @($c, $scanner)) {
  if (@($cd.volumesFrom).Count -gt 0 -and $null -ne $cd.volumesFrom) { Fail "$($cd.name) must not use volumesFrom: mounts must be declared in mountPoints (clamav would otherwise reach uploads and privacy-trust)" }
}
Ok 'no environmentFiles or volumesFrom; ses-manager keeps the image command and entryPoint'

# ClamAV sidecar: not essential (uploads fail closed while it is down), sized, health-checked, no app volumes.
if ($scanner.essential -ne $false) { Fail 'clamav must not be essential: the app keeps serving and uploads stay in quarantine while it is down' }
# ECS restarts a non-essential container only by its restartPolicy (Fargate Linux), when the container exits; the entrypoint of
# the derived image (infra/ecs/clamav) exits when clamd does. Without it, clamd stays down until the task is replaced.
if ($scanner.restartPolicy.enabled -isnot [bool] -or -not $scanner.restartPolicy.enabled) { Fail 'clamav must have restartPolicy.enabled=true: ECS does not restart a non-essential container without it' }
if (@($scanner.restartPolicy.ignoredExitCodes | Where-Object { $null -ne $_ }).Count -gt 0) { Fail 'clamav restartPolicy must not ignore exit codes: clamd would stay down after one of them' }
# ECS does not restart a container that exits before it ran for restartAttemptPeriod (300 seconds when absent). The entrypoint
# exits after at least 90 seconds (min_run_seconds in infra/ecs/clamav/ses-clamav-entrypoint.sh), so the period must be shorter.
$restartPeriod = $scanner.restartPolicy.restartAttemptPeriod
if (-not ($restartPeriod -is [int] -or $restartPeriod -is [long]) -or $restartPeriod -gt 89) {
  Fail 'clamav restartPolicy restartAttemptPeriod must be given and from 60 to 89: the entrypoint of the derived image guarantees a run of 90 seconds, and ECS does not restart a container that ran for less than this period'
}
# The app has no restartPolicy: when a start check refuses the configuration, the task must stop, so that the service (deployment
# circuit breaker, task count alarm) sees it. A restart inside the task would hide it.
if ($null -ne $c.restartPolicy -and ($c.restartPolicy.enabled -isnot [bool] -or $c.restartPolicy.enabled)) { Fail 'ses-manager must not have a restartPolicy (absent, or enabled=false): the service replaces the task, and a restart inside the task would hide a refused start' }
# The entrypoint of the derived image is part of the design (freshness of the signatures, exit of clamd, writable paths), and it
# reads only these settings. No secret goes to clamav, so a proxy that needs a password needs its own image.
foreach ($field in @('command', 'entryPoint', 'workingDirectory')) {
  if (Test-Given $scanner.$field) { Fail "clamav must keep the image $field (infra/ecs/clamav): the entrypoint decides on the freshness of the signatures and turns the exit of clamd into the exit of the container" }
}
$scannerSettings = @{}
foreach ($entry in @($scanner.environment | Where-Object { $_ })) {
  $settingName = [string]$entry.name
  if (@('CLAMAV_MAX_SIGNATURE_AGE_HOURS', 'CLAMAV_PRIVATE_MIRROR', 'CLAMAV_HTTP_PROXY_SERVER', 'CLAMAV_HTTP_PROXY_PORT') -cnotcontains $settingName -or $scannerSettings.ContainsKey($settingName)) {
    if (@(@($c.environment) + @($c.secrets) | ForEach-Object { [string]$_.name }) -notcontains $settingName) {
      Fail "clamav environment may hold only CLAMAV_MAX_SIGNATURE_AGE_HOURS, CLAMAV_PRIVATE_MIRROR, CLAMAV_HTTP_PROXY_SERVER and CLAMAV_HTTP_PROXY_PORT, each once: $settingName"
    }
  }
  $scannerSettings[$settingName] = [string]$entry.value
}
if ($scannerSettings.ContainsKey('CLAMAV_MAX_SIGNATURE_AGE_HOURS')) {
  $hours = $scannerSettings['CLAMAV_MAX_SIGNATURE_AGE_HOURS']
  if ($hours -cnotmatch '\A[1-9][0-9]{0,2}\z' -or [int]$hours -gt 168) { Fail 'CLAMAV_MAX_SIGNATURE_AGE_HOURS must be a whole number from 1 to 168 (the entrypoint uses 120 when it is absent)' }
}
$hostPattern = '(https?://)?[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?'
if ($scannerSettings.ContainsKey('CLAMAV_PRIVATE_MIRROR') -and $scannerSettings['CLAMAV_PRIVATE_MIRROR'] -cnotmatch "\A$hostPattern(:[0-9]{1,5})?\z") {
  Fail 'CLAMAV_PRIVATE_MIRROR must be a host name, with an optional http:// or https:// and port (no path, no credentials)'
}
# freshclam refuses any PrivateMirror that contains .clamav.net, in any case.
if ($scannerSettings.ContainsKey('CLAMAV_PRIVATE_MIRROR') -and $scannerSettings['CLAMAV_PRIVATE_MIRROR'] -match '\.clamav\.net') {
  Fail 'CLAMAV_PRIVATE_MIRROR must not be an official server (*.clamav.net): leave it out to use the official servers'
}
if ($scannerSettings.ContainsKey('CLAMAV_HTTP_PROXY_SERVER') -ne $scannerSettings.ContainsKey('CLAMAV_HTTP_PROXY_PORT')) {
  Fail 'CLAMAV_HTTP_PROXY_SERVER and CLAMAV_HTTP_PROXY_PORT must be given together'
}
if ($scannerSettings.ContainsKey('CLAMAV_HTTP_PROXY_SERVER')) {
  if ($scannerSettings['CLAMAV_HTTP_PROXY_SERVER'] -cnotmatch "\A$hostPattern\z") { Fail 'CLAMAV_HTTP_PROXY_SERVER must be a host name, with an optional http:// or https:// (no port, no credentials)' }
  $proxyPort = $scannerSettings['CLAMAV_HTTP_PROXY_PORT']
  if ($proxyPort -cnotmatch '\A[1-9][0-9]{0,4}\z' -or [int]$proxyPort -gt 65535) { Fail 'CLAMAV_HTTP_PROXY_PORT must be a port number' }
}
$containerMemory = 0
$containerCpu = 0
foreach ($cd in @($td.containerDefinitions)) { $containerMemory += [int]$cd.memory; $containerCpu += [int]$cd.cpu }
if ($containerMemory -gt [int]$td.memory) { Fail 'container memory limits exceed the task memory' }
if ($containerCpu -gt [int]$td.cpu) { Fail 'container cpu exceeds the task cpu' }
$scanHealth = ($scanner.healthCheck.command -join ' ')
if (-not $scanHealth -or $scanHealth -match '/actuator/') { Fail 'clamav needs its own health check command (not the app actuator)' }
# The sidecar handles untrusted uploads: read-only root filesystem, only its own bind volumes, no secrets, no app
# settings, no published port (files reach it over INSTREAM on the loopback only).
if ($scanner.readonlyRootFilesystem -ne $true) { Fail 'clamav must run with a read-only root filesystem (its writable paths are the clamav-* bind volumes)' }
foreach ($m in @($scanner.mountPoints)) {
  $vol = @($td.volumes | Where-Object { $_.name -eq $m.sourceVolume })[0]
  if (-not ([string]$m.sourceVolume).StartsWith('clamav-') -or -not $vol -or $vol.efsVolumeConfiguration) {
    Fail 'clamav may mount only its own clamav-* bind volumes (not uploads, privacy-trust, tmp or any EFS volume): files reach it over INSTREAM only'
  }
}
if (@($scanner.secrets).Count -gt 0 -and $null -ne $scanner.secrets) { Fail 'clamav must not receive secrets' }
$appSettingNames = @(@($c.environment) + @($c.secrets) | ForEach-Object { [string]$_.name })
$sharedNames = @(@($scanner.environment) | ForEach-Object { [string]$_.name } | Where-Object { $appSettingNames -contains $_ })
if ($sharedNames.Count -gt 0) { Fail ('clamav must not receive app settings: ' + ($sharedNames -join ',')) }
if (@($scanner.portMappings).Count -gt 0 -and $null -ne $scanner.portMappings) { Fail 'clamav must not publish a port: the app reaches clamd on 127.0.0.1' }
if ($scanner.logConfiguration.logDriver -ne 'awslogs') { Fail 'clamav awslogs driver' }
Ok 'clamav sidecar: not essential, restarted by its restartPolicy, sized within the task, own health check, read-only root filesystem, own bind volumes only, no secrets or app settings, no port, awslogs'

if ($Mode -eq 'Template') {
  if ($c.image -notmatch '@sha256:IMAGE_DIGEST$') { Fail 'IMAGE_DIGEST placeholder' }
  if ($scanner.image -notmatch '@sha256:CLAMAV_IMAGE_DIGEST$') { Fail 'CLAMAV_IMAGE_DIGEST placeholder' }
  Ok 'ECR@IMAGE_DIGEST and ECR@CLAMAV_IMAGE_DIGEST placeholders (not LOCAL_IMAGE_ID)'
} else {
  foreach ($cd in @($c, $scanner)) {
    if ([string]$cd.image -notmatch '@sha256:[0-9a-f]{64}$') { Fail "image of $($cd.name) must be pinned by a registry digest (<registry>/<repository>@sha256:<64 hex>), never a tag or LOCAL_IMAGE_ID" }
  }
  Ok 'images pinned by registry digests'
}

$hc = ($c.healthCheck.command -join ' ')
if ($hc -notmatch 'actuator/health/liveness') { Fail 'container healthCheck must be liveness' } else { Ok 'ECS container healthCheck=liveness' }
if ($hc -match 'actuator/health/readiness') { Fail 'container healthCheck must NOT be readiness' }

if ($Mode -eq 'Template') {
  $alb = $td._offlineAcceptanceNotes.albTargetGroupHealthCheck.path
  if ($alb -ne '/actuator/health/readiness') { Fail 'ALB path must be readiness' } else { Ok 'ALB TG path=/actuator/health/readiness (DEFERRED until real AWS)' }
} else {
  if ($doc.PSObject.Properties.Name -contains '_offlineAcceptanceNotes' -or $td.PSObject.Properties.Name -contains '_offlineAcceptanceNotes') {
    Fail '_offlineAcceptanceNotes must be removed before registering (ECS rejects unknown fields)'
  }
  Info 'the ALB target group health check is not part of a task definition: confirm /actuator/health/readiness with matcher 200 on the target group (forwarded-header-sanitize-notes 3.2)'
}

# Volumes: uploads (read-write) and the NF07 trust documents (read-only), both on EFS with transit encryption.
$volumeAp = @{}
foreach ($volumeName in @('uploads', $TrustVolume)) {
  $volume = @($td.volumes | Where-Object { $_.name -eq $volumeName })[0]
  if (-not $volume -or -not $volume.efsVolumeConfiguration) { Fail "volume $volumeName missing efsVolumeConfiguration" }
  $efs = $volume.efsVolumeConfiguration
  $ap = [string]$efs.authorizationConfig.accessPointId
  if ($Mode -eq 'Template') {
    $expectedAp = if ($volumeName -eq 'uploads') { 'fsap-PLACEHOLDER' } else { 'fsap-TRUST_PLACEHOLDER' }
    if ([string]$efs.fileSystemId -ne 'fs-PLACEHOLDER') { Fail "volume ${volumeName}: EFS fs id placeholder" }
    if ($ap -ne $expectedAp) { Fail "volume ${volumeName}: EFS accessPointId placeholder missing" }
  } else {
    if ([string]$efs.fileSystemId -notmatch '^fs-[0-9a-f]{8,}$') { Fail "volume ${volumeName}: EFS fileSystemId must be a real fs-<hex> id" }
    if ($ap -notmatch '^fsap-[0-9a-f]{8,}$') { Fail "volume ${volumeName}: EFS accessPointId must be a real fsap-<hex> id" }
  }
  if ([string]$efs.transitEncryption -ne 'ENABLED') { Fail "volume ${volumeName}: EFS transitEncryption must be ENABLED" }
  # The file system policy grants by the task role (deploy-runbook 1.6 item 11); without IAM the mount is anonymous.
  if ([string]$efs.authorizationConfig.iam -ne 'ENABLED') { Fail "volume ${volumeName}: EFS authorizationConfig.iam must be ENABLED (deploy-runbook 1.6 item 11)" }
  $volumeAp[$volumeName] = $ap
  (Assert-EfsRootDirectoryRule $volumeName $efs) | ForEach-Object { $lines.Add($_) }
}
if ($volumeAp['uploads'] -eq $volumeAp[$TrustVolume]) { Fail 'privacy-trust must use its own EFS access point, not the uploads one' }
$uploadsMount = @($c.mountPoints | Where-Object { $_.sourceVolume -eq 'uploads' })[0]
$trustMount = @($c.mountPoints | Where-Object { $_.sourceVolume -eq $TrustVolume })[0]
if (-not $uploadsMount -or $uploadsMount.containerPath -ne '/app/uploads' -or $uploadsMount.readOnly -eq $true) { Fail 'ses-manager must mount uploads read-write at /app/uploads' }
if (-not $trustMount -or $trustMount.readOnly -ne $true -or [string]$trustMount.containerPath -notmatch '^/[^.]') { Fail 'ses-manager must mount privacy-trust read-only at an absolute path (deploy-runbook 1.6 item 11)' }
$trustPath = ([string]$trustMount.containerPath).TrimEnd('/')
if ($trustPath -eq '' -or $trustPath -eq '/app' -or $trustPath -eq '/app/config' -or $trustPath.StartsWith('/app/config/') -or $trustPath -eq '/app/uploads' -or $trustPath.StartsWith('/app/uploads/')) {
  Fail 'privacy-trust must not mount at /, /app, /app/config (Spring working-directory config location) or /app/uploads (deploy-runbook 1.6 item 11)'
}
# The same rule for every mount of ses-manager, not only privacy-trust (recheck fe-e-code P3-1): no volume may land on a
# Spring working-directory config location (/app, /app/config and below; the image WORKDIR is /app), and containerPath
# must be written in normal form, because the container runtime normalizes //, /./ and /../ before it mounts
# (/app//config, /app/./config and /app/privacy-trust/../config all become /app/config).
foreach ($m in @($c.mountPoints)) {
  $mountName = [string]$m.sourceVolume
  $rawPath = [string]$m.containerPath
  if ($rawPath -notmatch '^/' -or $rawPath -match '//' -or $rawPath -match '(^|/)\.\.?(/|$)') {
    Fail "ses-manager mount ${mountName}: containerPath must be an absolute path in normal form (no //, /./ or /../): $rawPath"
  }
  $mountPath = $rawPath.TrimEnd('/')
  if ($mountPath -eq '' -or $mountPath -eq '/app' -or $mountPath -eq '/app/config' -or $mountPath.StartsWith('/app/config/')) {
    Fail "ses-manager mount ${mountName} must not mount at /, /app or /app/config (Spring working-directory config locations)"
  }
}
# The image starts the jar by an absolute path, so another working directory still starts the app but moves the Spring
# config locations ./ and ./config/ onto whatever is mounted there. command and entryPoint are refused for the same reason.
if ($null -ne $c.workingDirectory -and [string]$c.workingDirectory -ne '') {
  Fail 'ses-manager must keep the image working directory (workingDirectory moves the Spring config locations ./ and ./config/ onto a mounted volume)'
}
Ok 'uploads (read-write) and privacy-trust (read-only, own access point, outside /app/config) on EFS with transit encryption and IAM authorization'
Ok 'no ses-manager mount on a Spring config location, mount paths in normal form, image working directory kept'

# Writable paths under the read-only root filesystem (ENT-AWS-P01). A Fargate bind volume belongs to root with mode 0755
# unless the Dockerfile of the image declares the same absolute path as a VOLUME and gives it an owner before that (AWS
# document bind-mounts, read on 2026-11-29). So the bind volumes are exactly the paths that the images declare (Dockerfile and
# infra/ecs/clamav/Dockerfile; ContainerWritablePathTest compares them), and the containers run as the user of the image.
$declaredPaths = @{ $AppContainer = @('/tmp'); $ScannerContainer = @('/run/clamav', '/tmp', '/var/lib/clamav', '/var/log/clamav') }
foreach ($cd in @($c, $scanner)) {
  $mounted = @(foreach ($m in @($cd.mountPoints)) {
      $vol = @($td.volumes | Where-Object { $_.name -eq $m.sourceVolume })[0]
      if ($vol -and -not $vol.efsVolumeConfiguration) { if ($m.readOnly -eq $true) { "$($m.containerPath) (read-only)" } else { [string]$m.containerPath } }
    })
  $expectedPaths = $declaredPaths[[string]$cd.name]
  if ((@($mounted | Sort-Object) -join ', ') -cne (@($expectedPaths | Sort-Object) -join ', ')) {
    Fail "$($cd.name) bind volumes must be mounted read-write at exactly $($expectedPaths -join ', '): the image declares these paths as VOLUME with its own user as the owner, and the container cannot write to any other"
  }
  if ($null -ne $cd.user -and [string]$cd.user -ne '') { Fail "$($cd.name) must keep the user of the image: it owns the writable volumes" }
}
Ok 'bind volumes only at the paths the images declare as VOLUME, mounted read-write, image user kept'
if ($Mode -eq 'Template') { Ok 'EFS-ACTUAL=DEFERRED (template static only)' }

$envNames = @($c.environment | ForEach-Object { [string]$_.name })
$secretNames = @($c.secrets | ForEach-Object { [string]$_.name })
$allNames = $envNames + $secretNames

# Spring binds every spelling of a property name (APP_FEATURES_NF01_ENABLED, app.features.nf01.enabled, ...) to the same
# property, so names are compared by this key: upper case without '.', '_' and '-'.
function NameKey([string]$name) { ($name.ToUpperInvariant() -replace '[._-]', '') }

# Other characters (app.features[nf01].enabled, ...) could reach a property in a form NameKey does not cover.
$oddNames = @($allNames | Where-Object { $_ -cnotmatch '^[A-Za-z_][A-Za-z0-9_.-]*$' })
if ($oddNames.Count -gt 0) { Fail ('setting names must consist of letters, digits, _ . and - only: ' + ($oddNames -join ',')) }

# The same setting twice (also across environment and secrets, or in another spelling Spring binds to the same
# property) leaves the effective value to ordering; fail instead of guessing.
$byKey = @{}
foreach ($name in $allNames) {
  $key = NameKey $name
  if (-not $byKey.ContainsKey($key)) { $byKey[$key] = New-Object System.Collections.Generic.List[string] }
  $byKey[$key].Add($name)
}
$duplicates = @($byKey.Values | Where-Object { $_.Count -gt 1 } | ForEach-Object { $_ -join '/' })
if ($duplicates.Count -gt 0) { Fail ('settings given more than once: ' + ($duplicates -join ', ')) }
Ok 'each setting given once'

# Legacy feature switches and retired settings (the values moved to the settings of /feature-enablement, and the former
# sign-off and decision values that no longer exist; feature-enablement-console design section 10, deploy-runbook 1.0
# row 42; FE-E01). All 13 units are opened by one administrator inside /feature-enablement, so these
# names are refused in both phases, whether in environment, secrets or SPRING_APPLICATION_JSON, in any spelling. The
# two arrays match FeatureEnablementProductionValidator (checked by FeatureEnablementLegacySettingTest). The wildcard in
# Test-LegacyKey (FEATURENF*ENABLED, APPFEATURES*ENABLED) exists only on this side: it also refuses switch names the
# app does not bind to anything (FEATURE_NF08_ENABLED, FEATURE_NF07_RETENTION_ENABLED, ...), which is stricter than the
# app and is covered by the self-test cases that hit only the wildcard.
$legacySwitchKeys = @(
  'FEATURENF01ENABLED', 'APPFEATURESNF01ENABLED',
  'FEATURENF01DUALCONFIRMATIONENABLED', 'APPFEATURESNF01DUALCONFIRMATIONENABLED',
  'FEATURENF02ENABLED', 'APPFEATURESNF02ENABLED',
  'FEATURENF02CUSTOMERPORTALENABLED', 'APPFEATURESNF02CUSTOMERPORTALENABLED',
  'FEATURENF03ENABLED', 'APPFEATURESNF03ENABLED',
  'FEATURENF03CERTIFICATIONPIIENABLED', 'APPFEATURESNF03CERTIFICATIONPIIENABLED',
  'FEATURENF04ENABLED', 'APPFEATURESNF04ENABLED',
  'INTEGRATIONHUBPUBLICAPIENABLED',
  'INTEGRATIONHUBEXTERNALTRANSPORTENABLED',
  'FEATURENF06ENABLED', 'APPFEATURESNF06ENABLED',
  'PRIVACYRETENTIONENABLED',
  'PRIVACYDSARENABLED',
  'FEATURENF10ENABLED', 'APPFEATURESNF10ENABLED'
)
$legacySettingPrefixes = @(
  'FEATURENF01DUALCONFIRMATIONPRIVACYSIGNOFFREF', 'APPFEATURESNF01DUALCONFIRMATIONPRIVACYSIGNOFFREF',
  'IMPORTADMISSION', 'APPIMPORTCENTERADMISSION',
  'FEATURENF02CUSTOMERPORTALVISIBLESINCE', 'APPFEATURESNF02CUSTOMERPORTALVISIBLESINCE',
  'PRIVACYAPPROVAL', 'PRIVACYDSARDUEDAYS', 'PRIVACYDSARPACKAGEMAXAGE', 'PRIVACYDSARIDENTITYRULEREF',
  'INTEGRATIONHUBINBOUNDDECISIONID', 'INTEGRATIONHUBINBOUNDAPPROVALDIGEST',
  'INTEGRATIONHUBPUBLICAPIAPPROVALDECISIONID', 'INTEGRATIONHUBPUBLICAPIAPPROVALAPPROVALDIGEST',
  'INTEGRATIONHUBOUTBOUNDDECISIONID', 'INTEGRATIONHUBOUTBOUNDAPPROVALDIGEST',
  'INTEGRATIONHUBEXTERNALTRANSPORTAPPROVALDECISIONID', 'INTEGRATIONHUBEXTERNALTRANSPORTAPPROVALAPPROVALDIGEST'
)
function Test-LegacyKey([string]$k) {
  ($legacySwitchKeys -contains $k) -or ($k -match '^(FEATURENF[0-9A-Z]*ENABLED|APPFEATURES[0-9A-Z]*ENABLED)$') -or (@($legacySettingPrefixes | Where-Object { $k.StartsWith($_) }).Count -gt 0)
}
$legacyFound = @($allNames | Where-Object { Test-LegacyKey (NameKey $_) })
if ($legacyFound.Count -gt 0) {
  Fail ('legacy feature switches and retired settings must not be set in any phase; open features inside the system (/feature-enablement; deploy-runbook 1.0 row 42): ' + ($legacyFound -join ','))
}

# Settings judged by their value must be visible, so they belong in environment, not in the secret store.
$mustBeVisible = @('SPRING_PROFILES_ACTIVE', 'APP_SCHEDULING_ENABLED', 'SECURITY_BOOTSTRAP_ENABLED', 'SECURITY_BOOTSTRAP_EXPIRES_AT',
  'SECURITY_BOOTSTRAP_REOPEN_TICKET', 'BREAK_GLASS_USERNAMES', 'TRUSTED_PROXIES', 'TZ', 'FILE_SCANNER_HOST', 'FILE_SCANNER_PORT',
  'METRICS_SCRAPER_ENABLED', 'METRICS_SCRAPER_USERNAME', 'PRIVACY_TRUST_KMS_ANCHOR_FILE', 'FREEE_ENABLED', 'CLOUDSIGN_ENABLED',
  'LOCAL_LOGIN_ENABLED', 'OIDC_ENABLED', 'BREAK_GLASS_LOGIN_ENABLED', 'OIDC_REQUIRE_MFA_ASSURANCE', 'MFA_ENABLED',
  'MFA_REQUIRED_FOR_BREAK_GLASS', 'ALLOW_UNTRACKED_SESSIONS', 'AI_EXTERNAL_SEND_ENABLED', 'UPLOAD_BASE_PATH', 'SHUTDOWN_TIMEOUT',
  'FEATURE_ENABLEMENT_ALLOWED', 'INTEGRATION_HUB_BOUND_TENANT_ID', 'OIDC_ACCEPTED_MFA_AMR', 'OIDC_ACCEPTED_MFA_ACR',
  'PERSISTENT_SESSION_ENABLED', 'MFA_CURRENT_KEY_VERSION', 'LOGIN_MODE', 'EMERGENCY_ACCESS_EXPIRES_AT', 'EMERGENCY_ACCESS_TICKET')
$visibleKeys = @($mustBeVisible | ForEach-Object { NameKey $_ })
# BACKUP_QUIESCE_* (deploy-runbook 1.0 rows 31-41) are all judged by value.
$hidden = @($secretNames | Where-Object { $k = NameKey $_; $visibleKeys -contains $k -or $k.StartsWith('BACKUPQUIESCE') })
if ($hidden.Count -gt 0) { Fail ('settings checked by value must be in environment, not secrets: ' + ($hidden -join ',')) }

# Feature enablement (feature-enablement-console design section 10, deploy-runbook 1.0 row 42): features are opened inside
# the system, and the deployment carries only the emergency master switch. The app reads its raw text and refuses
# anything but true or false (yes, on, 1 and upper case bind as booleans in Spring, so they are refused here too); the
# operational values (APP_FEATURE_ENABLEMENT_*, FEATURE_ENABLEMENT_* other than the switch) must not be overridden.
$enablementAllowed = @($c.environment | Where-Object { $_.name -ceq 'FEATURE_ENABLEMENT_ALLOWED' } | ForEach-Object { [string]$_.value })
if ($enablementAllowed.Count -ne 1) { Fail 'FEATURE_ENABLEMENT_ALLOWED missing: set true (false only for the emergency stop and the first start after a restore) (deploy-runbook 1.0 row 42)' }
if ($enablementAllowed[0] -cne 'true' -and $enablementAllowed[0] -cne 'false') { Fail 'FEATURE_ENABLEMENT_ALLOWED must be exactly true or false: the app refuses yes, on, 1, upper case and spaces (deploy-runbook 1.0 row 42)' }
$enablementOverrides = @($allNames | Where-Object {
    $k = NameKey $_
    $k.StartsWith('APPFEATUREENABLEMENT') -or ($k.StartsWith('FEATUREENABLEMENT') -and $_ -cne 'FEATURE_ENABLEMENT_ALLOWED')
  })
if ($enablementOverrides.Count -gt 0) { Fail ('feature-enablement operational settings must not be set; only FEATURE_ENABLEMENT_ALLOWED (deploy-runbook 1.0 row 42): ' + ($enablementOverrides -join ',')) }
Ok "FEATURE_ENABLEMENT_ALLOWED=$($enablementAllowed[0]) in environment; no feature-enablement operational override"

# deploy-runbook.md section 4: prod alone, and no other profile or configuration source the validator cannot read.
$profiles = @($c.environment | Where-Object { $_.name -eq 'SPRING_PROFILES_ACTIVE' } | ForEach-Object { ([string]$_.value).Trim() })
if ($profiles.Count -ne 1 -or $profiles[0] -cne 'prod') { Fail 'SPRING_PROFILES_ACTIVE must be exactly prod (deploy-runbook 4)' }
$configSources = @($allNames | Where-Object {
    $k = NameKey $_
    $k -eq 'SPRINGPROFILESINCLUDE' -or $k.StartsWith('SPRINGPROFILESGROUP') -or $k.StartsWith('SPRINGCONFIG')
  })
if ($configSources.Count -gt 0) { Fail ('extra profile or configuration sources must not be set: ' + ($configSources -join ',')) }
$flyway = @($allNames | Where-Object { (NameKey $_).StartsWith('SPRINGFLYWAY') })
if ($flyway.Count -gt 0) { Fail ('spring.flyway settings such as SPRING_FLYWAY_ENABLED must not be set (deploy-runbook 4): ' + ($flyway -join ',')) }
Ok 'SPRING_PROFILES_ACTIVE=prod alone; value-checked settings in environment; no extra profile or config source; no Flyway setting'

# Canonical property names bind just like the short names declared in application*.yml and win over the yml
# defaults (APP_SECURITY_BOOTSTRAP_ENABLED reaches the property behind SECURITY_BOOTSTRAP_ENABLED, MANAGEMENT_* opens
# actuator endpoints). Under these property trees only the declared short names are allowed, so every such setting is
# one this validator reads (APP_UPLOAD_BASE_PATH would move the upload root off the current symlink). integration.hub is
# not among them: opening NF05 sets approval lists and the provider mode that have no short name (DG-05 draft
# section 4), and its two switches are caught above in any spelling.
$declared = New-Object System.Collections.Generic.HashSet[string]
# The delivered package has no source code: the release job writes the same names next to this script (declared-env.txt, taken from
# the application*.yml inside the release JAR). The repository never holds that file, so here the names always come from the yml.
$declaredList = Join-Path $PSScriptRoot 'declared-env.txt'
if (Test-Path -LiteralPath $declaredList -PathType Leaf) {
  foreach ($name in [System.IO.File]::ReadAllLines($declaredList)) {
    if ($name -cnotmatch '\A[A-Z][A-Z0-9_]*\z') { Fail "declared-env.txt has a line that is not a setting name: $name" }
    $null = $declared.Add($name)
  }
  if ($declared.Count -lt 1) { Fail 'declared-env.txt is empty' }
} else {
  foreach ($yml in @('application.yml', 'application-prod.yml')) {
    $ymlPath = Join-Path $RepoRoot "src\main\resources\$yml"
    if (-not (Test-Path $ymlPath)) { Fail "cannot read $yml to learn the declared environment variable names" }
    foreach ($m in [regex]::Matches((Get-Content $ymlPath -Raw), '\$\{([A-Z][A-Z0-9_]*)')) { $null = $declared.Add($m.Groups[1].Value) }
  }
}
$null = $declared.Add('APP_SCHEDULING_ENABLED')
# APPBACKUPQUIESCE: APP_BACKUP_QUIESCE_* / APP_BACKUPQUIESCE_* would bypass the BACKUP_QUIESCE_* checks below.
# SPRINGLIFECYCLE: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE would replace SHUTDOWN_TIMEOUT behind the stopTimeout check.
$guardedTrees = @('APPFEATURES', 'APPSECURITY', 'APPSCHEDULING', 'APPUPLOAD', 'APPBACKUPQUIESCE', 'MANAGEMENT', 'SPRINGMAIN',
  'SPRINGLIFECYCLE', 'SERVERFORWARDHEADERSSTRATEGY')
$canonical = @($allNames | Where-Object {
    $n = $_
    $k = NameKey $n
    @($guardedTrees | Where-Object { $k.StartsWith($_) }).Count -gt 0 -and -not $declared.Contains($n)
  })
if ($canonical.Count -gt 0) { Fail ('settings under guarded property trees must use the short names declared in application.yml: ' + ($canonical -join ',')) }
# The connection of the business database comes from DB_URL only (ENT-AWS-P34): another URL, driver, pool or driver property could
# weaken sslMode=VERIFY_IDENTITY. The app refuses that at start too (ProductionDatabaseConnectionGuard).
$connectionKeys = @('SPRINGDATASOURCEURL', 'SPRINGDATASOURCETYPE', 'SPRINGDATASOURCEDRIVERCLASSNAME', 'SPRINGDATASOURCEHIKARIJDBCURL',
  'SPRINGDATASOURCEHIKARIDRIVERCLASSNAME', 'SPRINGDATASOURCEHIKARIDATASOURCE')
$connection = @($allNames | Where-Object { $k = NameKey $_; @($connectionKeys | Where-Object { $k.StartsWith($_) }).Count -gt 0 })
if ($connection.Count -gt 0) { Fail ('the database connection must come from DB_URL only: ' + ($connection -join ',')) }
Ok 'no canonical-name override of feature switches, security, scheduling, upload, management or forwarded-header settings'

# Secrets and the property each one binds to (application*.yml), so that the canonical spelling of the property
# (SPRING_DATASOURCE_PASSWORD, APP_BATCH_TOKEN_SECRET, ...) is caught in environment as well.
$secretOnly = [ordered]@{
  'DB_PASSWORD' = 'spring.datasource.password'; 'DB_USERNAME' = 'spring.datasource.username'; 'DB_URL' = 'spring.datasource.url';
  'OIDC_CLIENT_SECRET' = 'app.security.oidc.client-secret'; 'BATCH_TOKEN_SECRET' = 'app.batch.token-secret';
  'SESSION_HASH_KEY' = 'app.security.session.hash-key'; 'MFA_ENCRYPTION_KEY' = 'app.security.mfa.encryption-key';
  'MFA_KEYRING_V2' = 'app.security.mfa.keyring.v2'; 'MFA_KEYRING_V3' = 'app.security.mfa.keyring.v3';
  'PWA_CONTEXT_SECRET' = 'app.pwa.context-secret'; 'BP_BANK_ACCOUNT_ENCRYPTION_KEY' = 'bp.bank-account-encryption-key';
  'CERTIFICATION_NUMBER_CRYPTO_KEYS_V1' = 'certification.number-crypto.keys.v1';
  'COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1' = 'compliance.gate.credential-crypto.keys.v1';
  'COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1' = 'compliance.gate.fingerprint-keys.default.keys.v1';
  'FREEE_CLIENT_SECRET' = 'freee.client-secret'; 'FREEE_TOKEN_ENCRYPTION_KEY' = 'freee.token-encryption-key';
  'METRICS_SCRAPER_PASSWORD' = 'app.metrics.scraper.password'
}
$secretKeys = @(foreach ($name in $secretOnly.Keys) { NameKey $name; NameKey $secretOnly[$name] })
$exposed = @($envNames | Where-Object { $secretKeys -contains (NameKey $_) })
if ($exposed.Count -gt 0) { Fail ('secrets in environment (use the secret store): ' + ($exposed -join ',')) }
# Names that look like secrets must not be in environment either, also when the table above does not list them
# (IMPORT_ROW_REFERENCE_HMAC_KEY, CERTIFICATION_NUMBER_CRYPTO_KEYS_V2, SMTP_PASSWORD, ...). Allowed: key versions.
$secretLikeAllowed = @('^[A-Z0-9_]*_CURRENT_KEY_VERSION$')
$secretLike = @($envNames | Where-Object {
    $u = ($_.ToUpperInvariant() -replace '[.-]', '_')
    ($u -match '(_SECRET|_PASSWORD|_KEY|_KEYS|_PEPPER)$' -or $u -match '_KEYS_' -or $u -match '^MFA_KEYRING_') -and @($secretLikeAllowed | Where-Object { $u -match $_ }).Count -eq 0
  })
if ($secretLike.Count -gt 0) { Fail ('names that look like secrets must come from the secret store, not environment: ' + ($secretLike -join ',')) }
# The template keeps every secret in Secrets Manager (a JSON key of a secret), so that one kind of permission and one place cover them all.
if ($Mode -eq 'Template') {
  $otherStore = @($c.secrets | Where-Object { [string]$_.valueFrom -cnotmatch '\Aarn:aws:secretsmanager:[a-z0-9-]+:[A-Za-z0-9_]+:secret:[A-Za-z0-9/_+=.@-]+:[A-Za-z0-9_]+::\z' } | ForEach-Object { [string]$_.name })
  if ($otherStore.Count -gt 0) { Fail ('template secrets must be references to a JSON key of a Secrets Manager secret (arn:aws:secretsmanager:...:secret:<name>:<json key>::): ' + ($otherStore -join ',')) }
}
Ok 'no secrets in environment[] (secret store references only)'

# ENT-AUTH-F1 (deploy-runbook 1.0 row 43): the login mode. LOGIN_MODE is given once in environment as exactly OIDC or LOCAL
# (case-sensitive, no space; the app compares the raw value). The app derives OIDC_ENABLED and LOCAL_LOGIN_ENABLED from it and
# refuses to start when either is given in any spelling, so they are refused here too. LOCAL keeps no OIDC setting other
# than the tenant (and the break-glass names and entry, which are read in both modes).
$loginModeValues = @($c.environment | Where-Object { [string]$_.name -ceq 'LOGIN_MODE' } | ForEach-Object { [string]$_.value })
if ($loginModeValues.Count -ne 1 -or ($loginModeValues[0] -cne 'OIDC' -and $loginModeValues[0] -cne 'LOCAL')) {
  Fail 'LOGIN_MODE must be given once in environment as exactly OIDC or LOCAL (deploy-runbook 1.0 row 43)'
}
$loginMode = $loginModeValues[0]
$derivedLoginKeys = @('OIDCENABLED', 'LOCALLOGINENABLED', 'APPSECURITYOIDCENABLED', 'APPSECURITYOIDCLOCALLOGINENABLED')
$derivedLogin = @($allNames | Where-Object { $k = NameKey $_; ($derivedLoginKeys -contains $k) -or $k.StartsWith('APPSECURITYLOGINMODES') })
if ($derivedLogin.Count -gt 0) {
  Fail ('OIDC_ENABLED and LOCAL_LOGIN_ENABLED follow LOGIN_MODE and must not be set (deploy-runbook 1.0 row 43): ' + ($derivedLogin -join ','))
}
if ($loginMode -ceq 'LOCAL') {
  $localOidcAllowed = @('OIDCTENANTID', 'APPSECURITYOIDCTENANTID', 'APPSECURITYOIDCBREAKGLASSUSERNAMES', 'APPSECURITYOIDCBREAKGLASSLOGINENABLED')
  $oidcLeft = @($allNames | Where-Object { $k = NameKey $_; ($k.StartsWith('OIDC') -or $k.StartsWith('APPSECURITYOIDC')) -and ($localOidcAllowed -notcontains $k) })
  if ($oidcLeft.Count -gt 0) {
    Fail ('LOGIN_MODE=LOCAL keeps no OIDC setting other than OIDC_TENANT_ID (deploy-runbook 1.0 rows 6-12): ' + ($oidcLeft -join ','))
  }
}
Ok "login mode $loginMode (OIDC_ENABLED and LOCAL_LOGIN_ENABLED not set)"

# deploy-runbook.md section 1.0: rows 1-26 are always required, except rows 6-12 (the IdP) in the LOCAL login mode; rows 27-30
# (freee) only with FREEE_ENABLED=true. Only the presence of each name is checked here; values stay placeholders in the template.
$requiredStartup = @('DB_URL','DB_USERNAME','DB_PASSWORD','TRUSTED_PROXIES','OIDC_TENANT_ID','LOGIN_MODE')
if ($loginMode -ceq 'OIDC') {
  $requiredStartup += @('OIDC_ISSUER_URI','OIDC_AUTHORIZATION_URI','OIDC_TOKEN_URI','OIDC_JWK_SET_URI','OIDC_USER_INFO_URI',
    'OIDC_CLIENT_ID','OIDC_CLIENT_SECRET')
}
$requiredStartup += @('MFA_ENCRYPTION_KEY','SESSION_HASH_KEY','BREAK_GLASS_USERNAMES',
  'BATCH_TOKEN_SECRET','PWA_CONTEXT_SECRET','BP_BANK_ACCOUNT_ENCRYPTION_KEY',
  'CERTIFICATION_NUMBER_CRYPTO_CURRENT_KEY_VERSION','CERTIFICATION_NUMBER_CRYPTO_KEYS_V1',
  'COMPLIANCE_CREDENTIAL_CURRENT_KEY_VERSION','COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1',
  'COMPLIANCE_GATE_FINGERPRINT_KEY_TENANTS','COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_CURRENT_KEY_VERSION',
  'COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1','ACCOUNTING_TENANT_IDS')
$freeeEnabled = @($c.environment | Where-Object { $_.name -eq 'FREEE_ENABLED' } | ForEach-Object { [string]$_.value })
$freeeOn = ($freeeEnabled -contains 'true')
if ($freeeOn) {
  $requiredStartup += @('FREEE_CLIENT_ID','FREEE_CLIENT_SECRET','FREEE_REDIRECT_URI','FREEE_TOKEN_ENCRYPTION_KEY')
}
$missing = @($requiredStartup | Where-Object { $allNames -notcontains $_ })
if ($missing.Count -gt 0) { Fail ("prod startup settings missing (deploy-runbook 1.0): " + ($missing -join ',')) }
if ($freeeOn) { Ok 'prod startup settings present (deploy-runbook 1.0 rows 1-30, freee on)' } else { Ok 'prod startup settings present (deploy-runbook 1.0 rows 1-26, freee off)' }

function EnvValues([string]$name) {
  @($c.environment | Where-Object { $_.name -eq $name } | ForEach-Object {
      if ($_.value -is [datetime]) { Fail "$name was read as a date and lost its offset: run with PowerShell 7.5 or later, or Windows PowerShell 5.1" }
      ([string]$_.value).Trim()
    })
}

# deploy-runbook.md section 1.0 operational settings and the 2026-11-18 decisions (section 1.6 items 6, 7, 11).
$requiredOperational = @('FILE_SCANNER_HOST','FILE_SCANNER_PORT','METRICS_SCRAPER_ENABLED','METRICS_SCRAPER_USERNAME','METRICS_SCRAPER_PASSWORD','PRIVACY_TRUST_KMS_ANCHOR_FILE','UPLOAD_BASE_PATH','INTEGRATION_HUB_BOUND_TENANT_ID')
$missingOperational = @($requiredOperational | Where-Object { $allNames -notcontains $_ })
if ($missingOperational.Count -gt 0) { Fail ("operational settings missing (deploy-runbook 1.0): " + ($missingOperational -join ',')) }
if (-not ((@(EnvValues 'FILE_SCANNER_HOST') | Where-Object { $_ -eq '127.0.0.1' -or $_ -eq 'localhost' }))) { Fail 'FILE_SCANNER_HOST must be the sidecar on the loopback (127.0.0.1)' }
if (-not ((@(EnvValues 'FILE_SCANNER_PORT')) -contains '3310')) { Fail 'FILE_SCANNER_PORT must be clamd 3310' }
if (-not ((@(EnvValues 'METRICS_SCRAPER_ENABLED') | ForEach-Object { $_.ToLowerInvariant() }) -contains 'true')) { Fail 'METRICS_SCRAPER_ENABLED=true missing: metrics are scraped through the ALB with the scraper account (deploy-runbook 1.6 item 7)' }
# Decided 2026-11-18 (deploy-runbook 1.6 item 11 (f)): the app writes under the relative symlink current, so that a
# restore switches versions with one rename. Both modes, exact name and value (no trimming, case-sensitive).
$uploadBase = @($c.environment | Where-Object { [string]$_.name -ceq 'UPLOAD_BASE_PATH' } | ForEach-Object { [string]$_.value })
if ($uploadBase.Count -ne 1 -or $uploadBase[0] -cne '/app/uploads/current') {
  Fail 'UPLOAD_BASE_PATH must be exactly /app/uploads/current (the current symlink under the uploads mount; deploy-runbook 1.6 item 11 (f))'
}
Ok 'ClamAV sidecar on 127.0.0.1:3310, metrics scraper on, PRIVACY_TRUST_KMS_ANCHOR_FILE present, UPLOAD_BASE_PATH=/app/uploads/current'
# The deployment tenant of NF05 (deploy-runbook 1.0, SRE-10): the same value from the first start on. The app starts without
# it, so only this check finds a missing one. Both modes and phases, exact name, and the raw value (no trimming) must have
# the form that the DG-05 digest accepts (IntegrationHubApprovalDigest.TENANT): the app does not trim the value for the OFF
# row fingerprint and the tenant binding, so a space around it would keep NF05 closed. A placeholder is refused with the
# others in the actual mode, and the value is not compared with OIDC_TENANT_ID. The canonical spelling of the property would
# win over this one (integration.hub is not among the guarded trees), so it is refused as well.
$boundTenant = @($c.environment | Where-Object { [string]$_.name -ceq 'INTEGRATION_HUB_BOUND_TENANT_ID' } | ForEach-Object { [string]$_.value })
if ($boundTenant.Count -ne 1 -or $boundTenant[0] -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._:-]{0,99}\z') {
  Fail 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment with the deployment tenant (1 to 100 characters of A-Z a-z 0-9 . _ : -, starting with a letter or digit, no space around it), the same value at every start (deploy-runbook 1.0, SRE-10)'
}
$boundTenantOther = @($allNames | Where-Object { (NameKey $_) -eq 'INTEGRATIONHUBTOPOLOGYBOUNDTENANTID' })
if ($boundTenantOther.Count -gt 0) { Fail ('the NF05 deployment tenant must be given only as INTEGRATION_HUB_BOUND_TENANT_ID: ' + ($boundTenantOther -join ',')) }
Ok 'INTEGRATION_HUB_BOUND_TENANT_ID in environment, in the form of a deployment tenant'

# deploy-runbook.md section 1.0 "values that must not be set": each of these stops the prod start.
$forbidden = [ordered]@{
  'BREAK_GLASS_LOGIN_ENABLED' = 'false';
  'OIDC_REQUIRE_MFA_ASSURANCE' = 'false'; 'MFA_ENABLED' = 'false'; 'MFA_REQUIRED_FOR_BREAK_GLASS' = 'false';
  'ALLOW_UNTRACKED_SESSIONS' = 'true'; 'PERSISTENT_SESSION_ENABLED' = 'false'; 'AI_EXTERNAL_SEND_ENABLED' = 'true'
}
foreach ($name in $forbidden.Keys) {
  if ((EnvValues $name | ForEach-Object { $_.ToLowerInvariant() }) -contains $forbidden[$name]) { Fail "$name=$($forbidden[$name]) stops the prod start (deploy-runbook 1.0)" }
}
if (((EnvValues 'CLOUDSIGN_ENABLED') | ForEach-Object { $_.ToLowerInvariant() }) -contains 'true' -and $allNames -notcontains 'CLOUDSIGN_CLIENT_ID') {
  Fail 'CLOUDSIGN_ENABLED=true without CLOUDSIGN_CLIENT_ID stops the prod start (deploy-runbook 1.0)'
}
# Spring also binds no, off and 0 as false, so the only value accepted for the persistent sessions is true (any case, no space).
$persistentSession = @($c.environment | Where-Object { (NameKey ([string]$_.name)) -eq 'PERSISTENTSESSIONENABLED' } | ForEach-Object { [string]$_.value })
if (@($persistentSession | Where-Object { $_ -ne 'true' }).Count -gt 0) { Fail 'PERSISTENT_SESSION_ENABLED must be true when it is given: no, off, 0 and other values disable the persistent sessions or stop the prod start (deploy-runbook 1.0)' }
Ok 'no value that deploy-runbook 1.0 forbids'

# MFA key rotation (deploy-runbook 1.0): a current version other than v1 needs its own key, given only as MFA_KEYRING_V2 or
# MFA_KEYRING_V3 from the secret store. v1 is MFA_ENCRYPTION_KEY, which is always required. The app refuses to start without
# the key of the current version, so a version without a key name (v4, V2) stops the start as well.
$mfaKeyNames = [ordered]@{ 'v1' = 'MFA_ENCRYPTION_KEY'; 'v2' = 'MFA_KEYRING_V2'; 'v3' = 'MFA_KEYRING_V3' }
# The raw value is compared: the app does not trim it, so a space around it would name a version without a key.
$mfaVersions = @($c.environment | Where-Object { (NameKey ([string]$_.name)) -eq 'MFACURRENTKEYVERSION' } | ForEach-Object { [string]$_.value })
foreach ($mfaVersion in @($mfaVersions | Where-Object { $_ -ne '' })) {
  $mfaKeyName = $null
  foreach ($known in $mfaKeyNames.Keys) { if ($known -ceq $mfaVersion) { $mfaKeyName = $mfaKeyNames[$known] } }
  if ($null -eq $mfaKeyName -or $secretNames -cnotcontains $mfaKeyName) {
    Fail 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets (MFA_ENCRYPTION_KEY, MFA_KEYRING_V2, MFA_KEYRING_V3): the app refuses to start without the key of the current version (deploy-runbook 1.0)'
  }
}
Ok 'the key of the current MFA key version is given in secrets'

# The amr / acr claim values that the app accepts as the MFA assurance of the IdP. Both names are optional: unset, the app
# uses the defaults of application.yml (amr mfa, otp, fido, fido2 and no acr). An empty OIDC_ACCEPTED_MFA_AMR turns the amr
# values off, so OIDC_ACCEPTED_MFA_ACR must then give one; with neither, nobody could log in and the app refuses to start.
# Commas alone count as empty. Another spelling is not read by the app (or only on some hosts), so it is refused.
# Values that do not mean multi-factor authentication are refused in any case (RFC 8176 amr values of one factor, of no
# factor or of an environment check, and acr 0 of OpenID Connect Core). The two lists match NON_MULTI_FACTOR_AMR and
# NON_MULTI_FACTOR_ACR of ProductionSecurityConfigurationValidator (checked by ProductionTaskDefinitionTemplateTest).
$mfaClaimNames = @('OIDC_ACCEPTED_MFA_AMR', 'OIDC_ACCEPTED_MFA_ACR')
$mfaClaimKeys = @($mfaClaimNames | ForEach-Object { NameKey $_ })
$mfaClaimOdd = @($allNames | Where-Object { $mfaClaimKeys -contains (NameKey $_) -and $mfaClaimNames -cnotcontains $_ })
if ($mfaClaimOdd.Count -gt 0) { Fail ('the accepted MFA claim values must be spelt exactly OIDC_ACCEPTED_MFA_AMR and OIDC_ACCEPTED_MFA_ACR: ' + ($mfaClaimOdd -join ',')) }
function Get-ClaimValues([string]$name) {
  EnvValues $name | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' }
}
function Test-ClaimValueGiven([string]$name) { @(Get-ClaimValues $name).Count -gt 0 }
$nonMultiFactorAmr = @('pwd', 'pin', 'kba', 'user', 'rba', 'geo', 'wia')
$nonMultiFactorAcr = @('0')
if (@(Get-ClaimValues 'OIDC_ACCEPTED_MFA_AMR' | Where-Object { $nonMultiFactorAmr -contains $_ }).Count -gt 0) {
  Fail 'OIDC_ACCEPTED_MFA_AMR holds a value that does not mean multi-factor authentication: the app refuses to start (deploy-runbook 1.0)'
}
if (@(Get-ClaimValues 'OIDC_ACCEPTED_MFA_ACR' | Where-Object { $nonMultiFactorAcr -contains $_ }).Count -gt 0) {
  Fail 'OIDC_ACCEPTED_MFA_ACR holds a value that does not mean multi-factor authentication: the app refuses to start (deploy-runbook 1.0)'
}
if ($envNames -ccontains 'OIDC_ACCEPTED_MFA_AMR' -and -not (Test-ClaimValueGiven 'OIDC_ACCEPTED_MFA_AMR') -and -not (Test-ClaimValueGiven 'OIDC_ACCEPTED_MFA_ACR')) {
  Fail 'OIDC_ACCEPTED_MFA_AMR is empty and OIDC_ACCEPTED_MFA_ACR gives no value: no OIDC login could carry the MFA assurance and the app refuses to start (deploy-runbook 1.0)'
}
Ok 'accepted MFA claim values: defaults, or at least one value given and none that does not mean multi-factor authentication'

# Backup write quiesce (deploy-runbook 1.0 rows 31-41). The app checks the
# same ranges when it binds them and refuses BACKUP_QUIESCE_ENABLED=false without a change ticket (U-7); checked here so that
# the definition fails before it is registered. Durations must be written as <number><unit> (ms, s, m, h, d): Spring would
# also take ISO-8601 and a bare number (milliseconds), which this validator refuses rather than guess.
$quiesceNames = @('BACKUP_QUIESCE_ENABLED', 'BACKUP_QUIESCE_DISABLED_TICKET', 'BACKUP_QUIESCE_POLL_INTERVAL',
  'BACKUP_QUIESCE_HEARTBEAT_INTERVAL', 'BACKUP_QUIESCE_FENCE_AFTER', 'BACKUP_QUIESCE_DRAIN_TIMEOUT_CHECKPOINT',
  'BACKUP_QUIESCE_DRAIN_TIMEOUT_FULL', 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT', 'BACKUP_QUIESCE_MAX_HOLD_FULL',
  'BACKUP_QUIESCE_STARTUP_WAIT_MAX', 'BACKUP_QUIESCE_RETENTION')
$quiesceOdd = @($allNames | Where-Object { (NameKey $_).StartsWith('BACKUPQUIESCE') -and $quiesceNames -cnotcontains $_ })
if ($quiesceOdd.Count -gt 0) { Fail ('backup quiesce settings must use the documented names (deploy-runbook 1.0 rows 31-41): ' + ($quiesceOdd -join ',')) }
$quiesceEnabled = @(EnvValues 'BACKUP_QUIESCE_ENABLED')
$quiesceTicket = @(EnvValues 'BACKUP_QUIESCE_DISABLED_TICKET' | Where-Object { $_ -ne '' })
if ($quiesceEnabled.Count -ne 1) { Fail 'BACKUP_QUIESCE_ENABLED must be given once in environment: true, or false only with BACKUP_QUIESCE_DISABLED_TICKET (deploy-runbook 1.0 row 31)' }
if ($Mode -eq 'Template') {
  if ($quiesceEnabled[0] -cne 'true' -or $quiesceTicket.Count -gt 0) {
    Fail 'the template must state BACKUP_QUIESCE_ENABLED=true without BACKUP_QUIESCE_DISABLED_TICKET (deploy-runbook 1.0 row 31)'
  }
} elseif ($quiesceEnabled[0] -ceq 'true') {
  if ($quiesceTicket.Count -gt 0) { Fail 'BACKUP_QUIESCE_DISABLED_TICKET belongs only to BACKUP_QUIESCE_ENABLED=false: remove it when the emergency stop ends (deploy-runbook 1.0 row 32)' }
} elseif ($quiesceEnabled[0] -ceq 'false') {
  if ($quiesceTicket.Count -ne 1 -or $quiesceTicket[0] -cnotmatch '^[A-Z][A-Z0-9]+-[0-9]+$') {
    Fail 'BACKUP_QUIESCE_ENABLED=false needs BACKUP_QUIESCE_DISABLED_TICKET in the change-ticket form ^[A-Z][A-Z0-9]+-[0-9]+$ such as CHG-1234 (the emergency stop; deploy-runbook 1.0 row 32)'
  }
  Info 'BACKUP_QUIESCE_ENABLED=false with a change ticket: the emergency stop is in effect, every backup fails and the RPO alert fires until it is set back to true (deploy-runbook 1.0)'
} else {
  Fail 'BACKUP_QUIESCE_ENABLED must be true or false (deploy-runbook 1.0 row 31)'
}
function DurationSeconds([string]$name, [string]$default) {
  $given = @(EnvValues $name)
  $value = if ($given.Count -gt 0) { $given[0] } else { $default }
  $m = [regex]::Match($value, '^([0-9]{1,9})(ms|s|m|h|d)$')
  if (-not $m.Success) { Fail "$name must be a whole number with a unit ms, s, m, h or d, such as 300s (deploy-runbook 1.0)" }
  $n = [double]$m.Groups[1].Value
  switch -CaseSensitive ($m.Groups[2].Value) {
    'ms' { return $n / 1000 }
    's' { return $n }
    'm' { return $n * 60 }
    'h' { return $n * 3600 }
    'd' { return $n * 86400 }
  }
}
$poll = DurationSeconds 'BACKUP_QUIESCE_POLL_INTERVAL' '1s'
$heartbeat = DurationSeconds 'BACKUP_QUIESCE_HEARTBEAT_INTERVAL' '5s'
$fence = DurationSeconds 'BACKUP_QUIESCE_FENCE_AFTER' '20s'
$drainCheckpoint = DurationSeconds 'BACKUP_QUIESCE_DRAIN_TIMEOUT_CHECKPOINT' '30s'
$drainFull = DurationSeconds 'BACKUP_QUIESCE_DRAIN_TIMEOUT_FULL' '600s'
$holdCheckpoint = DurationSeconds 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT' '300s'
$holdFull = DurationSeconds 'BACKUP_QUIESCE_MAX_HOLD_FULL' '3600s'
$startupWait = DurationSeconds 'BACKUP_QUIESCE_STARTUP_WAIT_MAX' '60s'
$retention = DurationSeconds 'BACKUP_QUIESCE_RETENTION' '30d'
$shutdown = DurationSeconds 'SHUTDOWN_TIMEOUT' '30s'
if (-not ($poll -ge 0.2 -and $poll -lt $heartbeat -and $heartbeat -lt $fence -and $fence -le 30)) {
  Fail 'BACKUP_QUIESCE_POLL_INTERVAL must be at least 200ms and shorter than BACKUP_QUIESCE_HEARTBEAT_INTERVAL, which must be shorter than BACKUP_QUIESCE_FENCE_AFTER, at most 30s (deploy-runbook 1.0 rows 33-35)'
}
if (-not (($fence - $heartbeat) -gt 13)) {
  Fail 'BACKUP_QUIESCE_FENCE_AFTER minus BACKUP_QUIESCE_HEARTBEAT_INTERVAL must be longer than 13 seconds, the longest a control statement can block (deploy-runbook 1.0 row 35)'
}
if (-not ($holdCheckpoint -ge 30 -and $holdCheckpoint -le 900 -and $drainCheckpoint -gt 0 -and $drainCheckpoint -lt $holdCheckpoint)) {
  Fail 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT must be 30s to 900s and BACKUP_QUIESCE_DRAIN_TIMEOUT_CHECKPOINT positive and shorter (deploy-runbook 1.0 rows 36 and 38)'
}
if (-not ($holdFull -ge 60 -and $holdFull -le 14400 -and $drainFull -gt 0 -and $drainFull -lt $holdFull)) {
  Fail 'BACKUP_QUIESCE_MAX_HOLD_FULL must be 60s to 4h and BACKUP_QUIESCE_DRAIN_TIMEOUT_FULL positive and shorter (deploy-runbook 1.0 rows 37 and 39)'
}
if (-not ($startupWait -ge 10 -and $startupWait -le 120)) { Fail 'BACKUP_QUIESCE_STARTUP_WAIT_MAX must be 10s to 120s (deploy-runbook 1.0 row 40)' }
if (-not ($retention -ge 86400 -and $retention -le 31536000)) { Fail 'BACKUP_QUIESCE_RETENTION must be 1d to 365d (deploy-runbook 1.0 row 41)' }
# A start that waits for a running quiesce must not be killed by the container health check (design 12.3).
$startPeriod = 0
if ($null -ne $c.healthCheck.startPeriod) { $startPeriod = [double]$c.healthCheck.startPeriod }
if ($startPeriod -lt ($startupWait + 120)) {
  Fail 'ses-manager healthCheck startPeriod must be at least BACKUP_QUIESCE_STARTUP_WAIT_MAX + 120 seconds (deploy-runbook 1.0 row 40)'
}
# ECS stops the container after stopTimeout: graceful shutdown (SHUTDOWN_TIMEOUT), the task executor (30 s) and a margin
# for the 10-second drain before the instance row is set to STOPPED (design 12.3). Fargate allows at most 120 seconds.
$stopTimeout = 0
if ($null -ne $c.stopTimeout) { $stopTimeout = [double]$c.stopTimeout }
if ($stopTimeout -lt ($shutdown + 60)) {
  Fail 'ses-manager stopTimeout must be at least SHUTDOWN_TIMEOUT + 60 seconds (90 with the default 30s; at most 120 on Fargate, so keep SHUTDOWN_TIMEOUT at 60s or less; deploy-runbook 1.0)'
}
Ok 'backup write quiesce: BACKUP_QUIESCE_ENABLED as required, BACKUP_QUIESCE_* within range, startPeriod >= startup wait + 120 s, stopTimeout >= SHUTDOWN_TIMEOUT + 60 s'

# Settings must reach the app as environment variables so that this validator sees them: no system property
# other than the time zone in the JVM option variables, and no guarded property in SPRING_APPLICATION_JSON.
foreach ($name in @('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS')) {
  if ($secretNames -contains $name) { Fail "$name must not come from the secret store: its contents could not be checked" }
  foreach ($value in @(EnvValues $name)) {
    if ($value -match '(^|\s)["'']?@') { Fail "$name must not read an @argfile: its contents could not be checked (deploy-runbook 1.0)" }
    if ($value -match '-XX:(VMOptionsFile|Flags)=') { Fail "$name must not read JVM options from a file (-XX:VMOptionsFile / -XX:Flags): its contents could not be checked (deploy-runbook 1.0)" }
    $props = @([regex]::Matches($value, '(?:^|\s)["'']?-D([^=\s"'']+)') | ForEach-Object { $_.Groups[1].Value })
    $other = @($props | Where-Object { $_ -ne 'user.timezone' })
    if ($other.Count -gt 0) { Fail ("$name sets system properties other than user.timezone: " + ($other -join ',') + ' (use environment variables; deploy-runbook 1.0)') }
  }
}
# Spring also reads SPRING_APPLICATION_JSON as spring.application.json or spring_application_json; only the name read
# below is allowed. From the secret store its contents could not be checked. compliance.* covers the fingerprint keys
# (deploy-runbook 1.0 rows 23-25), which go by their own variables so that the key stays in the secret store.
$jsonNames = @($allNames | Where-Object { (NameKey $_) -eq 'SPRINGAPPLICATIONJSON' })
$jsonOther = @($jsonNames | Where-Object { $_ -cne 'SPRING_APPLICATION_JSON' })
if ($jsonOther.Count -gt 0) { Fail ('SPRING_APPLICATION_JSON must be spelt exactly so that it is checked: ' + ($jsonOther -join ',')) }
if ($secretNames -contains 'SPRING_APPLICATION_JSON') {
  Fail 'SPRING_APPLICATION_JSON must not come from the secret store: its contents could not be checked; pass the fingerprint keys by their environment variable names (deploy-runbook 1.0 rows 23-25)'
}
$guarded = @('app.scheduling', 'app.security', 'spring.flyway', 'spring.profiles', 'feature', 'app.features',
  'app.importcenter', 'privacy', 'ai', 'server.forwardheadersstrategy', 'integration.hub', 'cloudsign', 'freee',
  'management', 'spring.config', 'spring.main', 'compliance', 'app.upload', 'app.backupquiesce', 'spring.lifecycle',
  'app.featureenablement', 'oidcacceptedmfaamr', 'oidcacceptedmfaacr', 'integrationhubboundtenantid',
  'persistentsessionenabled', 'mfakeyringv2', 'mfakeyringv3', 'mfacurrentkeyversion', 'loginmode', 'oidcenabled',
  'localloginenabled', 'emergencyaccessexpiresat', 'emergencyaccessticket')
# The feature-enablement settings, the master switch included, never come through SPRING_APPLICATION_JSON (deploy-runbook
# 1.0 row 42): app.feature-enablement.* and the FEATURE_ENABLEMENT_ALLOWED placeholder name in any spelling.
function Test-EnablementJsonKey([string]$k) {
  $flat = $k -replace '\.', ''
  $flat.StartsWith('featureenablement') -or $flat.StartsWith('appfeatureenablement')
}
function Get-JsonKeys([object]$node, [string]$prefix) {
  if ($node -is [System.Management.Automation.PSCustomObject]) {
    foreach ($p in $node.PSObject.Properties) {
      $key = if ($prefix) { "$prefix.$($p.Name)" } else { $p.Name }
      Get-JsonKeys $p.Value $key
    }
  } elseif ($prefix) {
    $prefix
  }
}
foreach ($json in @(EnvValues 'SPRING_APPLICATION_JSON')) {
  try { $parsed = $json | ConvertFrom-Json } catch { Fail 'SPRING_APPLICATION_JSON is not valid JSON' }
  $rawKeys = @(Get-JsonKeys $parsed '')
  $legacyJson = @($rawKeys | Where-Object { Test-LegacyKey ($_.ToUpperInvariant() -replace '[^A-Z0-9]', '') })
  if ($legacyJson.Count -gt 0) {
    Fail ('legacy feature switches and retired settings must not be set in SPRING_APPLICATION_JSON; open features inside the system (/feature-enablement; deploy-runbook 1.0 row 42): ' + ($legacyJson -join ','))
  }
  $keys = @($rawKeys | ForEach-Object { ($_.ToLowerInvariant() -replace '[_-]', '') })
  $hit = @($keys | Where-Object { $k = $_; (Test-EnablementJsonKey $k) -or @($guarded | Where-Object { $k -eq $_ -or $k.StartsWith("$_.") }).Count -gt 0 })
  if ($hit.Count -gt 0) { Fail ('SPRING_APPLICATION_JSON sets guarded properties: ' + ($hit -join ',') + ' (use environment variables)') }
}
Ok 'no system property or SPRING_APPLICATION_JSON override of the checked settings'

$breakGlass = @(EnvValues 'BREAK_GLASS_USERNAMES')
$anchorFile = @(EnvValues 'PRIVACY_TRUST_KMS_ANCHOR_FILE')
$schedulerValues = @(EnvValues 'APP_SCHEDULING_ENABLED' | ForEach-Object { $_.ToLowerInvariant() })
if ($ExpectedScheduler -eq 'Disabled') {
  if ($schedulerValues.Count -ne 1 -or $schedulerValues[0] -ne 'false') {
    Fail 'APP_SCHEDULING_ENABLED=false expected (-Scheduler Disabled): a missing value turns the scheduler on (deploy-runbook 2 and 4)'
  }
} else {
  if ($schedulerValues.Count -gt 0 -and $schedulerValues[0] -ne 'true') {
    Fail 'APP_SCHEDULING_ENABLED must be true or unset (-Scheduler Enabled): the core jobs would stay stopped (deploy-runbook 2 and 4)'
  }
}
Ok "scheduler as expected ($ExpectedScheduler)"

if ($Phase -eq 'Initial') {
  # deploy-runbook.md sections 4 and 4.2: one task in bootstrap mode, NF07 trust file empty. Features are opened inside
  # /feature-enablement after bootstrap ends (legacy switch variables are refused in both phases above).
  if (-not ((EnvValues 'SECURITY_BOOTSTRAP_ENABLED') -contains 'true')) { Fail 'SECURITY_BOOTSTRAP_ENABLED=true missing for the first start (deploy-runbook 4.2)' }
  $expires = @(EnvValues 'SECURITY_BOOTSTRAP_EXPIRES_AT')
  if ($expires.Count -ne 1 -or -not $expires[0]) { Fail 'SECURITY_BOOTSTRAP_EXPIRES_AT missing for the first start (deploy-runbook 4.2)' }
  if ($Mode -eq 'Actual') {
    if ($expires[0] -notmatch '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,9})?)?(Z|[+-]\d{2}:\d{2})$') {
      Fail 'SECURITY_BOOTSTRAP_EXPIRES_AT must be ISO-8601 with an offset, e.g. 2026-11-14T18:00:00+09:00 (deploy-runbook 4.2)'
    }
    $deadline = [DateTimeOffset]::Parse($expires[0], [System.Globalization.CultureInfo]::InvariantCulture)
    $now = [DateTimeOffset]::UtcNow
    if ($deadline -le $now) { Fail 'SECURITY_BOOTSTRAP_EXPIRES_AT is already past (deploy-runbook 4.2)' }
    if ($deadline -gt $now.AddHours(24)) {
      Fail 'SECURITY_BOOTSTRAP_EXPIRES_AT is more than 24 hours ahead: the start refuses it; set it right before the start and validate again (deploy-runbook 4.2)'
    }
  }
  if ($breakGlass.Count -ne 1 -or $breakGlass[0] -ne '') { Fail 'BREAK_GLASS_USERNAMES must be present and empty during bootstrap (deploy-runbook 4.2)' }
  if ($allNames -contains 'SECURITY_BOOTSTRAP_REOPEN_TICKET') { Fail 'SECURITY_BOOTSTRAP_REOPEN_TICKET must not be set for the first bootstrap (deploy-runbook 4.2; 5.7 only)' }
  if ($anchorFile.Count -ne 1 -or $anchorFile[0] -ne '') { Fail 'PRIVACY_TRUST_KMS_ANCHOR_FILE must be empty for the initial bootstrap start; set it from a steady start (deploy-runbook 1.6 item 11)' }
  Ok 'first start: bootstrap mode on, BREAK_GLASS_USERNAMES empty, NF07 trust empty'
} else {
  # deploy-runbook.md section 5.5: bootstrap off and exactly one break-glass name, the emergency account, not admin
  # (ENT-AUTH-F1: two daily administrators and one emergency account).
  if ((EnvValues 'SECURITY_BOOTSTRAP_ENABLED' | ForEach-Object { $_.ToLowerInvariant() }) | Where-Object { $_ -ne 'false' }) {
    Fail 'SECURITY_BOOTSTRAP_ENABLED must be removed once bootstrap ends (deploy-runbook 5.5)'
  }
  foreach ($name in @('SECURITY_BOOTSTRAP_EXPIRES_AT', 'SECURITY_BOOTSTRAP_REOPEN_TICKET')) {
    if ($allNames -contains $name) { Fail "$name must be removed once bootstrap ends (deploy-runbook 5.5)" }
  }
  $names = @(if ($breakGlass.Count -eq 1) { $breakGlass[0] -split ',' | ForEach-Object { $_.Trim() } })
  if ($names.Count -ne 1 -or @($names | Where-Object { $_ -notmatch '^[A-Za-z0-9._-]+$' }).Count -gt 0) {
    Fail 'BREAK_GLASS_USERNAMES must hold exactly one name of [A-Za-z0-9._-] after bootstrap (deploy-runbook 1.0 row 15, 5.5)'
  }
  if ($names[0].ToLowerInvariant() -eq 'admin') {
    Fail 'BREAK_GLASS_USERNAMES must name the emergency account, not the bootstrap account admin (deploy-runbook 1.0 row 15)'
  }
  if ($anchorFile.Count -ne 1) { Fail 'PRIVACY_TRUST_KMS_ANCHOR_FILE must be given once' }
  if ($anchorFile[0] -ne '' -and (-not $anchorFile[0].StartsWith("$trustPath/") -or $anchorFile[0] -match '(^|/)\.\.(/|$)' -or $anchorFile[0].Length -le ($trustPath.Length + 1))) {
    Fail 'PRIVACY_TRUST_KMS_ANCHOR_FILE must be empty or a file under the read-only privacy-trust mount (deploy-runbook 1.6 item 11)'
  }
  Ok 'after bootstrap: bootstrap settings removed, BREAK_GLASS_USERNAMES has one name, NF07 trust file empty or under the read-only mount'
}

# ENT-AUTH-F1 (deploy-runbook 1.0 rows 44-45, 5.4): the emergency entry opened by the deployment. Both settings or none; not with
# the first bootstrap; the ticket is 3 to 54 characters of A-Z a-z 0-9 . _ : # / - (the incident key column holds 64 characters
# including the 10-character prefix EMERGENCY:); the deadline is Japan time (+09:00). With
# real values, the deadline must lie in the future and within 4 hours (the app refuses anything else at the start).
$emergencyExpires = @(EnvValues 'EMERGENCY_ACCESS_EXPIRES_AT' | Where-Object { $_ })
$emergencyTicket = @(EnvValues 'EMERGENCY_ACCESS_TICKET' | Where-Object { $_ })
if ($emergencyExpires.Count -gt 1 -or $emergencyTicket.Count -gt 1 -or $emergencyExpires.Count -ne $emergencyTicket.Count) {
  Fail 'EMERGENCY_ACCESS_EXPIRES_AT and EMERGENCY_ACCESS_TICKET go together, once each (deploy-runbook 1.0 rows 44-45)'
}
if ($emergencyTicket.Count -eq 1) {
  if ($Phase -eq 'Initial') { Fail 'the emergency entry does not open with the first bootstrap start (deploy-runbook 5.4)' }
  if ($emergencyTicket[0] -cnotmatch '^[A-Za-z0-9._:#/-]{3,54}$') {
    Fail 'EMERGENCY_ACCESS_TICKET must be 3 to 54 characters of A-Z a-z 0-9 . _ : # / - (deploy-runbook 1.0 row 45)'
  }
  if ($emergencyExpires[0] -notmatch '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,9})?)?\+09:00$') {
    Fail 'EMERGENCY_ACCESS_EXPIRES_AT must be Japan time with +09:00, e.g. 2026-12-01T18:00:00+09:00 (deploy-runbook 1.0 row 44)'
  }
  if ($Mode -eq 'Actual') {
    $emergencyDeadline = [DateTimeOffset]::Parse($emergencyExpires[0], [System.Globalization.CultureInfo]::InvariantCulture)
    $emergencyNow = [DateTimeOffset]::UtcNow
    if ($emergencyDeadline -le $emergencyNow) { Fail 'EMERGENCY_ACCESS_EXPIRES_AT is already past (deploy-runbook 5.4)' }
    if ($emergencyDeadline -gt $emergencyNow.AddHours(4)) {
      Fail 'EMERGENCY_ACCESS_EXPIRES_AT must be within 4 hours of the start (deploy-runbook 1.0 row 44, 5.4)'
    }
  }
  Ok 'emergency entry: both settings, ticket and deadline in form'
} else {
  Ok 'emergency entry closed (EMERGENCY_ACCESS_* not set)'
}

if ($Mode -eq 'Actual') {
  # No placeholder may survive into the definition that is registered.
  $placeholder = 'PLACEHOLDER|ACCOUNT_ID|IMAGE_DIGEST'
  $left = New-Object System.Collections.Generic.List[string]
  foreach ($cd in @($c, $scanner)) {
    foreach ($e in @($cd.environment)) { if ([string]$e.value -match $placeholder) { $left.Add("$($cd.name) environment:$($e.name)") } }
    foreach ($s in @($cd.secrets)) { if ([string]$s.valueFrom -match $placeholder) { $left.Add("$($cd.name) secrets:$($s.name)") } }
    if ([string]$cd.image -match $placeholder) { $left.Add("$($cd.name) image") }
  }
  foreach ($field in @('executionRoleArn', 'taskRoleArn')) { if ([string]$td.$field -match $placeholder) { $left.Add($field) } }
  if ($left.Count -gt 0) { Fail ('placeholders left: ' + ($left -join ',')) }
  Ok 'no placeholder left in environment, secrets, roles or images'

  $trusted = @(EnvValues 'TRUSTED_PROXIES')
  if (($trusted -join ',') -match '(^|,)\s*(127\.|::1)') { Fail 'TRUSTED_PROXIES must not contain a loopback address (deploy-runbook SRE-3)' }
  Ok 'TRUSTED_PROXIES has no loopback'

  # deploy-runbook.md SRE-9: admin and the break-glass names are always refused (401) on the scrape endpoint.
  $scraper = @(EnvValues 'METRICS_SCRAPER_USERNAME')
  $refused = @('admin') + @(if ($breakGlass.Count -eq 1) { $breakGlass[0] -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ } })
  foreach ($u in $scraper) {
    if ($refused | Where-Object { $_.ToLowerInvariant() -eq $u.ToLowerInvariant() }) { Fail 'METRICS_SCRAPER_USERNAME must not be admin or a break-glass name (deploy-runbook SRE-9)' }
  }
  Ok 'METRICS_SCRAPER_USERNAME is not admin or a break-glass name'
}

# deploy-runbook.md sections 1.0 / 4: the JVM time zone must be Asia/Tokyo (account lock expiry and audit timestamps use it).
# TZ=Asia/Tokyo is required; a JAVA_TOOL_OPTIONS override must also keep -Duser.timezone=Asia/Tokyo.
$tz = @(EnvValues 'TZ')
if (-not ($tz -contains 'Asia/Tokyo')) { Fail 'TZ=Asia/Tokyo missing in environment (deploy-runbook 1.0 / 4)' }
foreach ($value in @(EnvValues 'JAVA_TOOL_OPTIONS')) {
  if ($value -notmatch '-Duser\.timezone=Asia/Tokyo') { Fail 'JAVA_TOOL_OPTIONS override drops -Duser.timezone=Asia/Tokyo' }
}
Ok 'JVM time zone Asia/Tokyo (TZ)'

if ($c.logConfiguration.logDriver -ne 'awslogs') { Fail 'awslogs driver' } else { Ok 'awslogs placeholder present' }
# The log group is created before the task, with a retention period (IaC or the installation steps; ENT-AWS-P01). The managed
# policy AmazonECSTaskExecutionRolePolicy has no logs:CreateLogGroup, so with that policy alone a task cannot create it, and a
# group created this way never expires. Refused in both modes: the offline compose and infra/local-aws do not read this
# template (local-aws creates its log group itself), so no flow needs it. The other options are required on Fargate.
foreach ($cd in @($c, $scanner)) {
  $logOptions = $cd.logConfiguration.options
  foreach ($option in @('awslogs-group', 'awslogs-region', 'awslogs-stream-prefix')) {
    if (-not [string]$logOptions.$option) { Fail "$($cd.name) logConfiguration needs $option" }
  }
  $createGroup = $logOptions.'awslogs-create-group'
  if ($null -ne $createGroup -and [string]$createGroup -cne 'false') { Fail "$($cd.name) must not create its log group: create it with a retention period first and set awslogs-create-group to false" }
}
Ok 'awslogs options present, the log group is not created by the task'
if ($Mode -eq 'Template') {
  Ok 'CloudWatch-ACTUAL=DEFERRED (no log delivery verified)'
  Ok 'executionRoleArn/taskRoleArn=IAM placeholders (IAM-ACTUAL=DEFERRED)'
  Ok 'ALB/SG/circuit-breaker/autoscaling=DEFERRED external IaC'
  Ok 'ECR push/registryDigest=OUT-OF-SCOPE (no AWS account)'
} else {
  Info 'not checked here: secret values behind the ARNs (the start validators check them), ALB, security groups, service desired count and deployment settings (deploy-runbook SRE-5)'
}
} catch {
  $message = $_.Exception.Message
  if (-not ($lines | Where-Object { $_ -eq "FAIL $message" })) { $lines.Add("FAIL $message") }
  throw
} finally {
  [System.IO.File]::WriteAllLines($evidenceFile, $lines.ToArray(), $utf8)
  Write-Host "evidence: $evidenceFile"
}

if (-not $SkipInlineNegativeSelfTest) {
  $null = Invoke-NegativeEfsSelfTest -OutEvidenceRoot $EvidenceRoot
}

Write-Host 'task-definition static validation PASS'
