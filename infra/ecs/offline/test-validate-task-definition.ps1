#Requires -Version 5.1
# Rule-by-rule positive and negative cases for validate-task-definition.ps1 - no AWS API, no Docker.
#
# Each case derives a task definition from the repository template, writes it to a new directory under the system
# temp directory and runs the validator on it in a child process of the same PowerShell (pwsh 7.5 or later, or
# Windows PowerShell 5.1). A positive case must exit 0; a negative case must exit non-zero with a FAIL line in the
# validator evidence that matches the expected message. The validator's inline EFS self-test is skipped in the children
# (the last negative case covers the same rule). Nothing is written inside the repository.
#
# CI does not run this. Run it after changing the validator, under both hosts (deploy-runbook section 4):
#   pwsh -NoProfile -File infra/ecs/offline/test-validate-task-definition.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File infra/ecs/offline/test-validate-task-definition.ps1
# -Filter <text> runs only the cases whose name contains the text.
param([string]$Filter = '')

$ErrorActionPreference = 'Stop'
$Validator = (Resolve-Path (Join-Path $PSScriptRoot 'validate-task-definition.ps1')).Path
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '..\task-definition.prod.json')).Path
$LocalTemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '..\task-definition.prod.local-login.json')).Path
$Self = (Get-Process -Id $PID).Path
$Utf8 = New-Object System.Text.UTF8Encoding $false
$Work = Join-Path ([System.IO.Path]::GetTempPath()) ('ses-td-selftest-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Work | Out-Null

# Start-Process joins an argument array with spaces without quoting it, so a path with a space would be split.
# Quote each argument by the Windows command-line rules and pass one string instead (same as the validator).
function ConvertTo-CommandLine([string[]]$arguments) {
  $quoted = foreach ($a in $arguments) {
    if ($a -ne '' -and $a -notmatch '[\s"]') { $a; continue }
    $s = [regex]::Replace($a, '(\\*)"', [System.Text.RegularExpressions.MatchEvaluator]{ param($m) ($m.Groups[1].Value * 2) + '\"' })
    $s = [regex]::Replace($s, '(\\+)$', [System.Text.RegularExpressions.MatchEvaluator]{ param($m) $m.Groups[1].Value * 2 })
    '"' + $s + '"'
  }
  $quoted -join ' '
}

function Read-Template([string]$path = $TemplatePath) {
  $raw = [System.IO.File]::ReadAllText($path)
  if ((Get-Command ConvertFrom-Json).Parameters.ContainsKey('DateKind')) { return ($raw | ConvertFrom-Json -DateKind String) }
  return ($raw | ConvertFrom-Json)
}
function App($td) { @($td.containerDefinitions | Where-Object { $_.name -eq 'ses-manager' })[0] }
function Scanner($td) { @($td.containerDefinitions | Where-Object { $_.name -eq 'clamav' })[0] }
function Vol($td, [string]$name) { @($td.volumes | Where-Object { $_.name -eq $name })[0] }
function Set-Prop($obj, [string]$name, $value) { $obj | Add-Member -NotePropertyName $name -NotePropertyValue $value -Force }
function Set-Env($cd, [string]$name, [string]$value) {
  $hit = @($cd.environment | Where-Object { $_.name -ceq $name })
  if ($hit.Count -gt 0) { $hit[0].value = $value; return }
  Set-Prop $cd 'environment' (@($cd.environment | Where-Object { $_ }) + [pscustomobject]@{ name = $name; value = $value })
}
function Remove-Env($cd, [string]$name) { Set-Prop $cd 'environment' @($cd.environment | Where-Object { $_.name -cne $name }) }
function Add-Secret($cd, [string]$name) {
  $arn = "arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses/prod/app:${name}::"
  Set-Prop $cd 'secrets' (@($cd.secrets | Where-Object { $_ }) + [pscustomobject]@{ name = $name; valueFrom = $arn })
}

# The template with real-looking values: passes -Mode Actual -Phase Initial. -path picks the login mode template (OIDC by
# default; the LOCAL template has no IdP settings to fill in).
function New-Initial([string]$path = $TemplatePath) {
  $td = Read-Template $path
  $null = $td.PSObject.Properties.Remove('_offlineAcceptanceNotes')
  $td.executionRoleArn = 'arn:aws:iam::123456789012:role/ecsTaskExecutionRole'
  $td.taskRoleArn = 'arn:aws:iam::123456789012:role/ecsTaskRole'
  $app = App $td
  $scan = Scanner $td
  $app.image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-manager-pro@sha256:' + ('a' * 64)
  $scan.image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-clamav@sha256:' + ('b' * 64)
  Set-Env $app 'TRUSTED_PROXIES' '10.0.0.0/16'
  foreach ($n in @('OIDC_ISSUER_URI', 'OIDC_AUTHORIZATION_URI', 'OIDC_TOKEN_URI', 'OIDC_JWK_SET_URI', 'OIDC_USER_INFO_URI')) {
    if (@($app.environment | Where-Object { $_.name -ceq $n }).Count -gt 0) {
      Set-Env $app $n ('https://idp.example.invalid/' + $n.ToLowerInvariant())
    }
  }
  Set-Env $app 'METRICS_SCRAPER_USERNAME' 'prometheus-scraper'
  $expires = [DateTimeOffset]::Now.AddHours(2).ToString("yyyy-MM-dd'T'HH:mm:sszzz", [System.Globalization.CultureInfo]::InvariantCulture)
  Set-Env $app 'SECURITY_BOOTSTRAP_EXPIRES_AT' $expires
  foreach ($s in @($app.secrets)) { $s.valueFrom = ([string]$s.valueFrom).Replace('ACCOUNT_ID', '123456789012') }
  $uploads = (Vol $td 'uploads').efsVolumeConfiguration
  $trust = (Vol $td 'privacy-trust').efsVolumeConfiguration
  $uploads.fileSystemId = 'fs-0123456789abcdef0'
  $trust.fileSystemId = 'fs-0123456789abcdef0'
  $uploads.authorizationConfig.accessPointId = 'fsap-0123456789abcdef0'
  $trust.authorizationConfig.accessPointId = 'fsap-0fedcba9876543210'
  return $td
}

# After deploy-runbook section 5.5: bootstrap settings removed, one break-glass name (the emergency account), scheduler as given.
function New-Steady([string]$scheduler, [string]$path = $TemplatePath) {
  $td = New-Initial $path
  $app = App $td
  Remove-Env $app 'SECURITY_BOOTSTRAP_ENABLED'
  Remove-Env $app 'SECURITY_BOOTSTRAP_EXPIRES_AT'
  Set-Env $app 'BREAK_GLASS_USERNAMES' 'bg-emergency1'
  Set-Env $app 'APP_SCHEDULING_ENABLED' $scheduler
  return $td
}

# The emergency entry (deploy-runbook 5.4): a Japan-time deadline $hours from now and a change ticket.
function Set-Emergency($cd, [double]$hours, [string]$ticket = 'SEC-2026-12') {
  $jst = [DateTimeOffset]::UtcNow.ToOffset([TimeSpan]::FromHours(9)).AddHours($hours)
  Set-Env $cd 'EMERGENCY_ACCESS_EXPIRES_AT' $jst.ToString("yyyy-MM-dd'T'HH:mm:sszzz", [System.Globalization.CultureInfo]::InvariantCulture)
  Set-Env $cd 'EMERGENCY_ACCESS_TICKET' $ticket
}

$Initial = @('-Mode', 'Actual', '-Phase', 'Initial')
$SteadyOn = @('-Mode', 'Actual', '-Phase', 'Steady', '-Scheduler', 'Enabled')
$SteadyOff = @('-Mode', 'Actual', '-Phase', 'Steady', '-Scheduler', 'Disabled')
$Results = New-Object System.Collections.Generic.List[string]
$script:Mismatch = 0
$script:Index = 0

# $Expect: 'PASS', or a regex that a FAIL line of the validator evidence must match.
function Case([string]$Name, [string[]]$ValidatorArgs, [string]$Expect, [scriptblock]$Build) {
  if ($Filter -and $Name -notlike "*$Filter*") { return }
  $script:Index++
  $dir = Join-Path $Work ('case-' + $script:Index)
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $td = & $Build
  if ($td -is [string]) {
    $file = $td
  } else {
    $file = Join-Path $dir 'task-definition.json'
    [System.IO.File]::WriteAllText($file, ($td | ConvertTo-Json -Depth 32), $Utf8)
  }
  $evidence = Join-Path $dir 'ev'
  $arguments = @('-NoProfile')
  if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
  $arguments += @('-File', $Validator) + $ValidatorArgs + @('-TaskDefinitionPath', $file, '-EvidenceRoot', $evidence, '-SkipInlineNegativeSelfTest')
  $out = Join-Path $dir 'out.txt'
  $err = Join-Path $dir 'err.txt'
  $p = Start-Process -FilePath $Self -ArgumentList (ConvertTo-CommandLine $arguments) -Wait -PassThru -NoNewWindow -RedirectStandardOutput $out -RedirectStandardError $err
  $stdout = if (Test-Path $out) { [System.IO.File]::ReadAllText($out) } else { '' }
  $evidenceFile = Join-Path $evidence 'task-definition-validation.txt'
  $failLines = @(if (Test-Path $evidenceFile) { [System.IO.File]::ReadAllLines($evidenceFile) | Where-Object { $_.StartsWith('FAIL ') } })
  if ($Expect -eq 'PASS') {
    $ok = ($p.ExitCode -eq 0 -and $failLines.Count -eq 0 -and $stdout -match 'task-definition static validation PASS')
    $seen = if ($failLines.Count -gt 0) { $failLines[0] } else { "exit=$($p.ExitCode)" }
  } else {
    $ok = ($p.ExitCode -ne 0 -and $stdout -notmatch 'task-definition static validation PASS' -and @($failLines | Where-Object { $_ -match $Expect }).Count -gt 0)
    $seen = if ($failLines.Count -gt 0) { $failLines[0] } else { "exit=$($p.ExitCode), no FAIL line" }
  }
  if (-not $ok) { $script:Mismatch++ }
  $mark = if ($ok) { 'OK ' } else { 'NG ' }
  $kind = if ($Expect -eq 'PASS') { 'positive' } else { 'negative' }
  $Results.Add("$mark [$kind] $Name -> $seen")
}

try {
  # ---- positive cases
  Case 'template as is (-Mode Template)' @() 'PASS' { $TemplatePath }
  Case 'actual, first start' $Initial 'PASS' { New-Initial }
  Case 'actual, describe-task-definition wrapper' $Initial 'PASS' { [pscustomobject]@{ taskDefinition = (New-Initial) } }
  Case 'steady, scheduler enabled' $SteadyOn 'PASS' { New-Steady 'true' }
  Case 'steady, scheduler enabled and unset' $SteadyOn 'PASS' { $td = New-Steady 'true'; Remove-Env (App $td) 'APP_SCHEDULING_ENABLED'; $td }
  Case 'steady, scheduler disabled (drain revision)' $SteadyOff 'PASS' { New-Steady 'false' }
  Case 'steady, NF05 infrastructure settings that stay in deployment (DG-05 draft 4.1)' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $app = App $td
    Set-Env $app 'INTEGRATION_HUB_PUBLIC_API_APPROVAL_ALLOWED_CLIENT_CIDRS' '10.1.0.0/24'
    Set-Env $app 'INTEGRATION_HUB_EXTERNAL_TRANSPORT_APPROVAL_ALLOWED_DESTINATIONS' 'hooks.partner.example:443'
    Set-Env $app 'INTEGRATION_HUB_SECURITY_TRUSTED_PROXIES' '10.0.0.0/16'
    Set-Env $app 'PRIVACY_DSAR_DEADLINE_WARNING_DAYS' '7'
    Set-Env $app 'PRIVACY_JOURNAL_EXPECTED_SCHEMA' 'privacy_journal'
    Add-Secret $app 'INTEGRATION_HUB_PUBLIC_ID_KEY'
    Add-Secret $app 'INTEGRATION_HUB_CRYPTO_KEYS_V1'
    Add-Secret $app 'PRIVACY_JOURNAL_DATASOURCE_PASSWORD'
    $td }
  Case 'actual, SPRING_APPLICATION_JSON in environment without checked settings' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"logging":{"level":{"root":"INFO"}}}'; $td }
  Case 'actual, secret-like names in secrets and key versions in environment' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $app = App $td
    Add-Secret $app 'IMPORT_ROW_REFERENCE_HMAC_KEY'; Add-Secret $app 'CERTIFICATION_NUMBER_CRYPTO_KEYS_V2'; Add-Secret $app 'SMTP_PASSWORD'
    Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'v1'; Set-Env $app 'INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION' 'v1'; $td }
  Case 'actual, privacy-trust on its own EFS file system (deploy-runbook 1.6 item 11 (e))' $Initial 'PASS' {
    $td = New-Initial; (Vol $td 'privacy-trust').efsVolumeConfiguration.fileSystemId = 'fs-0fedcba9876543210'; $td }
  Case 'actual, JAVA_TOOL_OPTIONS with the time zone and a heap option' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'JAVA_TOOL_OPTIONS' '-Duser.timezone=Asia/Tokyo -XX:MaxRAMPercentage=75'; $td }

  # ---- ECS API and Fargate limits (ENT-AWS-P01): a value outside them is refused at RegisterTaskDefinition
  $EcsRange = 'is refused by ECS'
  Case 'ECS limits: lower bounds of the clamav health check' $Initial 'PASS' {
    $td = New-Initial; $h = (Scanner $td).healthCheck
    Set-Prop $h 'startPeriod' 0; Set-Prop $h 'interval' 5; Set-Prop $h 'timeout' 2; Set-Prop $h 'retries' 1; $td }
  Case 'ECS limits: upper bounds of the clamav health check' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $h = (Scanner $td).healthCheck
    Set-Prop $h 'startPeriod' 300; Set-Prop $h 'interval' 300; Set-Prop $h 'timeout' 60; Set-Prop $h 'retries' 10; $td }
  Case 'ECS limits: health check with the ECS defaults (values absent)' $Initial 'PASS' {
    $td = New-Initial; Set-Prop (Scanner $td) 'healthCheck' ([pscustomobject]@{ command = @('CMD-SHELL', 'clamdcheck.sh || exit 1') }); $td }
  Case 'ECS limits: app startPeriod 300 and stopTimeout 120' $Initial 'PASS' {
    $td = New-Initial; (App $td).healthCheck.startPeriod = 300; (App $td).stopTimeout = 120; $td }
  Case 'ECS limits: clamav stopTimeout 2 and startTimeout 120' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'stopTimeout' 2; Set-Prop (Scanner $td) 'startTimeout' 120; $td }
  Case 'ECS limits: clamav startPeriod 600 in the template (the value before ENT-AWS-P01)' @() "clamav healthCheck startPeriod .* $EcsRange" {
    $td = Read-Template; Set-Prop (Scanner $td).healthCheck 'startPeriod' 600; $td }
  foreach ($bad in @(@('startPeriod', -1), @('startPeriod', 301), @('interval', 4), @('interval', 301), @('timeout', 1), @('timeout', 61), @('retries', 0), @('retries', 11))) {
    $badField = [string]$bad[0]; $badValue = [int]$bad[1]
    Case "ECS limits: clamav healthCheck $badField $badValue" $Initial "clamav healthCheck $badField .* $EcsRange" {
      $td = New-Initial; Set-Prop (Scanner $td).healthCheck $badField $badValue; $td }
    Case "ECS limits: ses-manager healthCheck $badField $badValue" $SteadyOn "ses-manager healthCheck $badField .* $EcsRange" {
      $td = New-Steady 'true'; Set-Prop (App $td).healthCheck $badField $badValue; $td }
  }
  Case 'ECS limits: startPeriod as a string' $Initial "clamav healthCheck startPeriod .* $EcsRange" {
    $td = New-Initial; Set-Prop (Scanner $td).healthCheck 'startPeriod' '300'; $td }
  Case 'ECS limits: interval with a fraction' $Initial "clamav healthCheck interval .* $EcsRange" {
    $td = New-Initial; Set-Prop (Scanner $td).healthCheck 'interval' 30.5; $td }
  Case 'ECS limits: ses-manager stopTimeout 121' $Initial "ses-manager stopTimeout .* $EcsRange" {
    $td = New-Initial; (App $td).stopTimeout = 121; $td }
  Case 'ECS limits: clamav stopTimeout 1' $Initial "clamav stopTimeout .* $EcsRange" {
    $td = New-Initial; Set-Prop (Scanner $td) 'stopTimeout' 1; $td }
  Case 'ECS limits: clamav stopTimeout 121' $SteadyOn "clamav stopTimeout .* $EcsRange" {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'stopTimeout' 121; $td }
  Case 'ECS limits: ses-manager startTimeout 121' $Initial "ses-manager startTimeout .* $EcsRange" {
    $td = New-Initial; Set-Prop (App $td) 'startTimeout' 121; $td }
  Case 'ECS limits: health check command without CMD or CMD-SHELL' $Initial 'clamav healthCheck command must start with CMD or CMD-SHELL' {
    $td = New-Initial; (Scanner $td).healthCheck.command = @('clamdcheck.sh'); $td }
  foreach ($cdName in @('ses-manager', 'clamav')) {
    Case "Fargate: linuxParameters.tmpfs of $cdName (refused as a product decision, Fargate supports it)" $Initial "$cdName must not use linuxParameters.tmpfs: this product mounts bind volumes" {
      $td = New-Initial; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
      Set-Prop $cd 'linuxParameters' ([pscustomobject]@{ tmpfs = @([pscustomobject]@{ containerPath = '/tmp'; size = 256; mountOptions = @('uid=10001', 'mode=1777') }) }); $td }
    foreach ($entry in @(@('privileged', $true), @('disableNetworking', $true), @('dnsSearchDomains', @('example.invalid')), @('dnsServers', @('10.0.0.2')),
        @('dockerSecurityOptions', @('no-new-privileges')), @('extraHosts', @([pscustomobject]@{ hostname = 'a'; ipAddress = '10.0.0.3' })), @('links', @('a:b')), @('hostname', 'app'))) {
      $field = [string]$entry[0]
      Case "Fargate: $field of $cdName" $Initial "not supported on Fargate: $cdName $field" {
        $td = New-Initial; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
        Set-Prop $cd $field $entry[1]; $td }
    }
    foreach ($entry in @(@('sharedMemorySize', 64), @('devices', @([pscustomobject]@{ hostPath = '/dev/fuse' })), @('maxSwap', 128), @('maxSwap', 0), @('swappiness', 60), @('swappiness', 0))) {
      $field = [string]$entry[0]
      Case "Fargate: linuxParameters.$field $($entry[1]) of $cdName" $SteadyOn "not supported on Fargate: $cdName linuxParameters.$field" {
        $td = New-Steady 'true'; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
        if ($null -eq $cd.linuxParameters) { Set-Prop $cd 'linuxParameters' ([pscustomobject]@{}) }
        Set-Prop $cd.linuxParameters $field $entry[1]; $td }
    }
    Case "Fargate: GPU of $cdName" $Initial "not supported on Fargate: $cdName resourceRequirements" {
      $td = New-Initial; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
      Set-Prop $cd 'resourceRequirements' @([pscustomobject]@{ type = 'GPU'; value = '1' }); $td }
    Case "Fargate: capability NET_ADMIN of $cdName" $Initial "not supported on Fargate: $cdName linuxParameters.capabilities.add NET_ADMIN" {
      $td = New-Initial; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
      if ($null -eq $cd.linuxParameters) { Set-Prop $cd 'linuxParameters' ([pscustomobject]@{}) }
      Set-Prop $cd.linuxParameters 'capabilities' ([pscustomobject]@{ add = @('SYS_PTRACE', 'NET_ADMIN') }); $td }
    Case "dependsOn of $cdName" $Initial "$cdName must not use dependsOn" {
      $td = New-Initial; $cd = if ($cdName -eq 'clamav') { Scanner $td } else { App $td }
      Set-Prop $cd 'dependsOn' @([pscustomobject]@{ containerName = 'clamav'; condition = 'HEALTHY' }); $td }
  }
  Case 'Fargate: empty and default values (describe-task-definition)' $Initial 'PASS' {
    $td = New-Initial; Set-Prop $td 'placementConstraints' @()
    foreach ($cd in @((App $td), (Scanner $td))) {
      Set-Prop $cd 'privileged' $false; Set-Prop $cd 'links' @(); Set-Prop $cd 'dnsServers' @(); Set-Prop $cd 'dependsOn' @(); Set-Prop $cd 'command' @()
      Set-Prop $cd 'resourceRequirements' @(); Set-Prop $cd 'hostname' ''
      if ($null -eq $cd.linuxParameters) { Set-Prop $cd 'linuxParameters' ([pscustomobject]@{}) }
      Set-Prop $cd.linuxParameters 'tmpfs' @(); Set-Prop $cd.linuxParameters 'devices' @()
      Set-Prop $cd.linuxParameters 'capabilities' ([pscustomobject]@{ add = @(); drop = @() })
    }; $td }
  Case 'Fargate: capability SYS_PTRACE and dropped capabilities' $Initial 'PASS' {
    $td = New-Initial; Set-Prop (App $td).linuxParameters 'capabilities' ([pscustomobject]@{ add = @('SYS_PTRACE'); drop = @('ALL') }); $td }
  foreach ($entry in @(@('ipcMode', 'host'), @('pidMode', 'task'), @('placementConstraints', @([pscustomobject]@{ type = 'memberOf'; expression = 'attribute:ecs.os-type == linux' })))) {
    $field = [string]$entry[0]
    Case "Fargate: task $field" $Initial "task $field must not be set" { $td = New-Initial; Set-Prop $td $field $entry[1]; $td }
  }
  foreach ($size in @(21, 200)) {
    Case "ephemeralStorage $size GiB" $Initial 'PASS' { $td = New-Initial; Set-Prop $td 'ephemeralStorage' ([pscustomobject]@{ sizeInGiB = $size }); $td }
  }
  Case 'ephemeralStorage without sizeInGiB (required by ECS)' $Initial 'ephemeralStorage needs sizeInGiB' {
    $td = New-Initial; Set-Prop $td 'ephemeralStorage' ([pscustomobject]@{}); $td }
  Case 'runtimePlatform LINUX X86_64' $Initial 'PASS' {
    $td = New-Initial; Set-Prop $td 'runtimePlatform' ([pscustomobject]@{ cpuArchitecture = 'X86_64'; operatingSystemFamily = 'LINUX' }); $td }
  Case 'runtimePlatform empty' $SteadyOn 'PASS' { $td = New-Steady 'true'; Set-Prop $td 'runtimePlatform' ([pscustomobject]@{}); $td }
  foreach ($platform in @(@('ARM64', 'LINUX'), @('X86_64', 'WINDOWS_SERVER_2022_CORE'), @('arm64', ''))) {
    Case "runtimePlatform $($platform -join '/')" $Initial 'runtimePlatform must be LINUX on X86_64' {
      $td = New-Initial; Set-Prop $td 'runtimePlatform' ([pscustomobject]@{ cpuArchitecture = $platform[0]; operatingSystemFamily = $platform[1] }); $td }
  }
  foreach ($size in @(20, 201)) {
    Case "ephemeralStorage $size GiB" $SteadyOn "ephemeralStorage sizeInGiB .* $EcsRange" { $td = New-Steady 'true'; Set-Prop $td 'ephemeralStorage' ([pscustomobject]@{ sizeInGiB = $size }); $td }
  }
  Case 'Fargate: host path of the tmp volume' $Initial 'not supported on Fargate: volume tmp host.sourcePath' {
    $td = New-Initial; Set-Prop (Vol $td 'tmp') 'host' ([pscustomobject]@{ sourcePath = '/mnt/tmp' }); $td }
  Case 'Fargate: empty host of the tmp volume (describe-task-definition)' $Initial 'PASS' {
    $td = New-Initial; Set-Prop (Vol $td 'tmp') 'host' ([pscustomobject]@{}); $td }
  Case 'Fargate: dockerVolumeConfiguration' $Initial 'not supported on Fargate: volume clamav-tmp dockerVolumeConfiguration' {
    $td = New-Initial; Set-Prop (Vol $td 'clamav-tmp') 'dockerVolumeConfiguration' ([pscustomobject]@{ scope = 'task' }); $td }

  # ---- writable paths (ENT-AWS-P01): a Fargate bind volume belongs to root (0755) unless the image declares the path as a
  # VOLUME and sets its owner, so only those paths are writable and the container must keep the user of the image
  $OwnedPaths = 'bind volumes must be mounted read-write at exactly'
  Case 'writable paths: ses-manager without the /tmp mount' $Initial "ses-manager $OwnedPaths /tmp" {
    $td = New-Initial; $app = App $td; Set-Prop $app 'mountPoints' @($app.mountPoints | Where-Object { $_.sourceVolume -ne 'tmp' }); $td }
  Case 'writable paths: ses-manager without the /tmp mount in the template' @() "ses-manager $OwnedPaths /tmp" {
    $td = Read-Template; $app = App $td; Set-Prop $app 'mountPoints' @($app.mountPoints | Where-Object { $_.sourceVolume -ne 'tmp' }); $td }
  Case 'writable paths: ses-manager /tmp read-only' $SteadyOn "ses-manager $OwnedPaths /tmp" {
    $td = New-Steady 'true'; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'tmp' })[0]).readOnly = $true; $td }
  Case 'writable paths: ses-manager bind volume at a path the image does not declare' $Initial "ses-manager $OwnedPaths /tmp" {
    $td = New-Initial; $app = App $td
    Set-Prop $td 'volumes' (@($td.volumes) + [pscustomobject]@{ name = 'extra' })
    Set-Prop $app 'mountPoints' (@($app.mountPoints) + [pscustomobject]@{ sourceVolume = 'extra'; containerPath = '/app/work'; readOnly = $false }); $td }
  Case 'writable paths: clamav without /run/clamav' $Initial "clamav $OwnedPaths /run/clamav" {
    $td = New-Initial; $scan = Scanner $td; Set-Prop $scan 'mountPoints' @($scan.mountPoints | Where-Object { $_.sourceVolume -ne 'clamav-run' }); $td }
  Case 'writable paths: clamav database at another path' $SteadyOn "clamav $OwnedPaths /run/clamav" {
    $td = New-Steady 'true'; (@((Scanner $td).mountPoints | Where-Object { $_.sourceVolume -eq 'clamav-db' })[0]).containerPath = '/var/clamav'; $td }
  Case 'writable paths: user override of ses-manager' $Initial 'ses-manager must keep the user of the image' {
    $td = New-Initial; Set-Prop (App $td) 'user' '0'; $td }
  Case 'writable paths: user override of clamav' $SteadyOn 'clamav must keep the user of the image' {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'user' 'root'; $td }

  # ---- restartPolicy (ENT-AWS-P01): ECS does not restart a non-essential container without it
  foreach ($goodPeriod in @(60, 89)) {
    Case "restartPolicy: clamav restartAttemptPeriod $goodPeriod and an empty ignoredExitCodes" $Initial 'PASS' {
      $td = New-Initial; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true; restartAttemptPeriod = $goodPeriod; ignoredExitCodes = @() }); $td }
  }
  $PeriodRule = 'clamav restartPolicy restartAttemptPeriod must be given and from 60 to 89'
  foreach ($longPeriod in @(90, 300, 1800)) {
    Case "restartPolicy: clamav restartAttemptPeriod $longPeriod (the entrypoint guarantees 90 seconds only)" $Initial $PeriodRule {
      $td = New-Initial; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true; restartAttemptPeriod = $longPeriod }); $td }
  }
  Case 'restartPolicy: clamav restartAttemptPeriod absent (the ECS default is 300)' $SteadyOn $PeriodRule {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true }); $td }
  Case 'restartPolicy: clamav restartAttemptPeriod absent in the template' @() $PeriodRule {
    $td = Read-Template; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true }); $td }
  Case 'restartPolicy: clamav without it' $Initial 'clamav must have restartPolicy.enabled=true' {
    $td = New-Initial; $null = (Scanner $td).PSObject.Properties.Remove('restartPolicy'); $td }
  Case 'restartPolicy: clamav without it in the template' @() 'clamav must have restartPolicy.enabled=true' {
    $td = Read-Template; $null = (Scanner $td).PSObject.Properties.Remove('restartPolicy'); $td }
  Case 'restartPolicy: clamav disabled' $SteadyOn 'clamav must have restartPolicy.enabled=true' {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $false }); $td }
  Case 'restartPolicy: clamav enabled as a string' $Initial 'clamav must have restartPolicy.enabled=true' {
    $td = New-Initial; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = 'true' }); $td }
  Case 'restartPolicy: clamav with ignored exit codes' $Initial 'clamav restartPolicy must not ignore exit codes' {
    $td = New-Initial; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true; restartAttemptPeriod = 60; ignoredExitCodes = @(0, 1) }); $td }
  foreach ($badPeriod in @(59, 1801)) {
    Case "restartPolicy: clamav restartAttemptPeriod $badPeriod" $Initial "clamav restartPolicy restartAttemptPeriod .* $EcsRange" {
      $td = New-Initial; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true; restartAttemptPeriod = $badPeriod }); $td }
  }
  Case 'restartPolicy: ses-manager with it' $Initial 'ses-manager must not have a restartPolicy' {
    $td = New-Initial; Set-Prop (App $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true; restartAttemptPeriod = 60 }); $td }
  Case 'restartPolicy: ses-manager without enabled (required by ECS)' $Initial 'ses-manager must not have a restartPolicy' {
    $td = New-Initial; Set-Prop (App $td) 'restartPolicy' ([pscustomobject]@{ restartAttemptPeriod = 60 }); $td }
  Case 'restartPolicy: ses-manager enabled as a string' $Initial 'ses-manager must not have a restartPolicy' {
    $td = New-Initial; Set-Prop (App $td) 'restartPolicy' ([pscustomobject]@{ enabled = 'false' }); $td }
  Case 'restartPolicy: clamav without enabled (required by ECS)' $SteadyOn 'clamav must have restartPolicy.enabled=true' {
    $td = New-Steady 'true'; Set-Prop (Scanner $td) 'restartPolicy' ([pscustomobject]@{ restartAttemptPeriod = 60 }); $td }
  Case 'restartPolicy: ses-manager with it disabled' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Prop (App $td) 'restartPolicy' ([pscustomobject]@{ enabled = $false }); $td }

  # ---- the entrypoint and the settings of the derived ClamAV image (ENT-AWS-P01b)
  foreach ($entry in @(@('command', @('clamd')), @('entryPoint', @('/init')), @('workingDirectory', '/tmp'))) {
    $field = [string]$entry[0]
    Case "clamav $field override" $Initial "clamav must keep the image $field" { $td = New-Initial; Set-Prop (Scanner $td) $field $entry[1]; $td }
  }
  function New-ScannerEnv([hashtable]$values) {
    $td = New-Initial
    Set-Prop (Scanner $td) 'environment' @($values.Keys | ForEach-Object { [pscustomobject]@{ name = $_; value = $values[$_] } })
    $td
  }
  foreach ($hours in @('1', '48', '168')) {
    Case "clamav CLAMAV_MAX_SIGNATURE_AGE_HOURS=$hours" $Initial 'PASS' { New-ScannerEnv @{ CLAMAV_MAX_SIGNATURE_AGE_HOURS = $hours } }
  }
  foreach ($hours in @('', '0', '169', '048', '4.5', '-1', '48h', ' 48')) {
    Case "clamav CLAMAV_MAX_SIGNATURE_AGE_HOURS='$hours'" $Initial 'CLAMAV_MAX_SIGNATURE_AGE_HOURS must be a whole number from 1 to 168' {
      New-ScannerEnv @{ CLAMAV_MAX_SIGNATURE_AGE_HOURS = $hours } }
  }
  Case 'clamav private mirror and proxy' $Initial 'PASS' {
    New-ScannerEnv @{ CLAMAV_PRIVATE_MIRROR = 'https://mirror.example.invalid:8443'; CLAMAV_HTTP_PROXY_SERVER = 'http://proxy.example.invalid'; CLAMAV_HTTP_PROXY_PORT = '3128' } }
  foreach ($mirror in @('database.clamav.net', 'https://DB.ClamAV.NET', 'db.jp.clamav.net:443')) {
    Case "clamav CLAMAV_PRIVATE_MIRROR $mirror (freshclam refuses it)" $Initial 'CLAMAV_PRIVATE_MIRROR must not be an official server' {
      New-ScannerEnv @{ CLAMAV_PRIVATE_MIRROR = $mirror } }
  }
  Case 'clamav CLAMAV_PRIVATE_MIRROR with a name that only resembles the official one' $Initial 'PASS' {
    New-ScannerEnv @{ CLAMAV_PRIVATE_MIRROR = 'myclamav.network.example' } }
  foreach ($mirror in @('', 'mirror example', "mirror.example`nUser root", 'user:pass@mirror.example', 'https://mirror.example/path', '-mirror')) {
    Case ('clamav CLAMAV_PRIVATE_MIRROR that is not a host: ' + ($mirror -replace '\s', '_')) $Initial 'CLAMAV_PRIVATE_MIRROR must be a host name' {
      New-ScannerEnv @{ CLAMAV_PRIVATE_MIRROR = $mirror } }
  }
  Case 'clamav proxy with credentials' $Initial 'CLAMAV_HTTP_PROXY_SERVER must be a host name' {
    New-ScannerEnv @{ CLAMAV_HTTP_PROXY_SERVER = 'http://user:pass@proxy.example.invalid'; CLAMAV_HTTP_PROXY_PORT = '3128' } }
  foreach ($port in @('', '0', '65536', '31x')) {
    Case "clamav CLAMAV_HTTP_PROXY_PORT='$port'" $Initial 'CLAMAV_HTTP_PROXY_PORT must be a port number' {
      New-ScannerEnv @{ CLAMAV_HTTP_PROXY_SERVER = 'proxy.example.invalid'; CLAMAV_HTTP_PROXY_PORT = $port } }
  }
  Case 'clamav proxy server without the port' $Initial 'CLAMAV_HTTP_PROXY_SERVER and CLAMAV_HTTP_PROXY_PORT must be given together' {
    New-ScannerEnv @{ CLAMAV_HTTP_PROXY_SERVER = 'proxy.example.invalid' } }
  Case 'clamav proxy port without the server' $Initial 'CLAMAV_HTTP_PROXY_SERVER and CLAMAV_HTTP_PROXY_PORT must be given together' {
    New-ScannerEnv @{ CLAMAV_HTTP_PROXY_PORT = '3128' } }
  Case 'clamav setting that the entrypoint does not read' $Initial 'clamav environment may hold only' { New-ScannerEnv @{ CLAMAV_NO_CLAMD = 'true' } }
  Case 'clamav setting given twice' $Initial 'clamav environment may hold only' {
    $td = New-Initial
    Set-Prop (Scanner $td) 'environment' @([pscustomobject]@{ name = 'CLAMAV_MAX_SIGNATURE_AGE_HOURS'; value = '48' }, [pscustomobject]@{ name = 'CLAMAV_MAX_SIGNATURE_AGE_HOURS'; value = '168' }); $td }

  # ---- awslogs (ENT-AWS-P01): the log group is created with a retention period before the task, not by the task
  Case 'awslogs: awslogs-create-group absent (the ECS default is false)' $Initial 'PASS' {
    $td = New-Initial; foreach ($cd in @((App $td), (Scanner $td))) { $null = $cd.logConfiguration.options.PSObject.Properties.Remove('awslogs-create-group') }; $td }
  Case 'awslogs: ses-manager awslogs-create-group true' $Initial 'ses-manager must not create its log group' {
    $td = New-Initial; Set-Prop (App $td).logConfiguration.options 'awslogs-create-group' 'true'; $td }
  Case 'awslogs: clamav awslogs-create-group true in the template' @() 'clamav must not create its log group' {
    $td = Read-Template; Set-Prop (Scanner $td).logConfiguration.options 'awslogs-create-group' 'true'; $td }
  Case 'awslogs: clamav awslogs-create-group True (other spelling)' $SteadyOn 'clamav must not create its log group' {
    $td = New-Steady 'true'; Set-Prop (Scanner $td).logConfiguration.options 'awslogs-create-group' 'True'; $td }
  foreach ($logOption in @('awslogs-group', 'awslogs-region', 'awslogs-stream-prefix')) {
    Case "awslogs: ses-manager without $logOption" $Initial "ses-manager logConfiguration needs $logOption" {
      $td = New-Initial; $null = (App $td).logConfiguration.options.PSObject.Properties.Remove($logOption); $td }
    Case "awslogs: clamav without $logOption" $SteadyOn "clamav logConfiguration needs $logOption" {
      $td = New-Steady 'true'; $null = (Scanner $td).logConfiguration.options.PSObject.Properties.Remove($logOption); $td }
  }

  # ---- task and container sizes (ENT-AWS-P01): the template keeps its values; a definition with real values may use any
  # Fargate combination that leaves the app and clamd their minimum
  function Set-Size($td, [string]$taskCpu, [string]$taskMemory, $appCpu, $appMemory, $scanCpu, $scanMemory) {
    Set-Prop $td 'cpu' $taskCpu; Set-Prop $td 'memory' $taskMemory
    Set-Prop (App $td) 'cpu' $appCpu; Set-Prop (App $td) 'memory' $appMemory
    Set-Prop (Scanner $td) 'cpu' $scanCpu; Set-Prop (Scanner $td) 'memory' $scanMemory
  }
  $goodSizes = @(
    @('1024', '6144', 512, 2048, 512, 4096), @('1024', '8192', 768, 4096, 256, 4096), @('2048', '5120', 1024, 2048, 1024, 3072),
    @('2048', '16384', 1024, 12288, 1024, 4096), @('4096', '8192', 3072, 4096, 1024, 4096), @('4096', '30720', 2048, 16384, 2048, 4096),
    @('8192', '16384', 6144, 12288, 2048, 4096), @('16384', '32768', 12288, 24576, 4096, 8192))
  foreach ($size in $goodSizes) {
    Case "size: $($size -join '/')" $Initial 'PASS' { $td = New-Initial; Set-Size $td @size; $td }
  }
  $badSizes = @(
    @('2048', '6000', 1024, 2048, 1024, 3072), @('2048', '17408', 1024, 2048, 1024, 4096), @('1024', '9216', 512, 2048, 512, 4096),
    @('3072', '8192', 1024, 2048, 1024, 4096), @('4096', '7168', 1024, 2048, 1024, 4096), @('8192', '18432', 1024, 2048, 1024, 4096),
    @('2 vCPU', '6144', 1024, 2048, 1024, 4096), @('2048', '6 GB', 1024, 2048, 1024, 4096), @('512', '6144', 256, 2048, 256, 4096))
  foreach ($size in $badSizes) {
    Case "size: $($size -join '/') is refused" $Initial 'task cpu/memory must be a Fargate combination' { $td = New-Initial; Set-Size $td @size; $td }
  }
  Case 'size: another valid size in the template' @() 'must be the template values 2048/6144' {
    $td = Read-Template; Set-Size $td '4096' '8192' 2048 4096 2048 4096; $td }
  Case 'size: another clamav size in the template' @() 'clamav container cpu/memory must be 1024/4096' {
    $td = Read-Template; Set-Size $td '2048' '6144' 1024 2048 1024 3584; $td }
  Case 'size: another clamav cpu in the template' @() 'clamav container cpu/memory must be 1024/4096' {
    $td = Read-Template; Set-Size $td '2048' '6144' 1024 2048 512 4096; $td }
  Case 'size: another app size in the template' @() 'ses-manager container cpu/memory must be 1024/2048' {
    $td = Read-Template; Set-Size $td '2048' '6144' 1024 2560 1024 3584; $td }
  Case 'size: app memory below 2048' $Initial 'ses-manager needs a container memory hard limit of at least 2048' {
    $td = New-Initial; Set-Size $td '2048' '6144' 1024 1024 1024 4096; $td }
  Case 'size: app without a memory hard limit' $SteadyOn 'ses-manager needs a container memory hard limit of at least 2048' {
    $td = New-Steady 'true'; $null = (App $td).PSObject.Properties.Remove('memory'); $td }
  Case 'size: app memory as a string' $Initial 'ses-manager needs a container memory hard limit of at least 2048' {
    $td = New-Initial; Set-Prop (App $td) 'memory' '2048'; $td }
  Case 'size: app without cpu' $Initial 'ses-manager needs a container cpu of at least 256' {
    $td = New-Initial; $null = (App $td).PSObject.Properties.Remove('cpu'); $td }
  Case 'size: clamav memory below 3072' $Initial 'clamav needs a container memory hard limit of at least 3072' {
    $td = New-Initial; Set-Size $td '2048' '6144' 1024 2048 1024 2048; $td }
  Case 'size: clamav cpu below 256' $SteadyOn 'clamav needs a container cpu of at least 256' {
    $td = New-Steady 'true'; Set-Size $td '2048' '6144' 1024 2048 128 4096; $td }
  Case 'size: container memory above the task memory' $Initial 'container memory limits exceed the task memory' {
    $td = New-Initial; Set-Size $td '2048' '6144' 1024 3072 1024 4096; $td }
  Case 'size: container cpu above the task cpu' $Initial 'container cpu exceeds the task cpu' {
    $td = New-Initial; Set-Size $td '2048' '6144' 1536 2048 1024 4096; $td }

  # ---- negative cases added for the e8dcf83c review (P3-2 to P3-6), EFS IAM rule, and FE-E01 legacy settings
  Case 'profile PROD (upper case)' $Initial 'SPRING_PROFILES_ACTIVE must be exactly prod' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_PROFILES_ACTIVE' 'PROD'; $td }
  Case 'profile Prod (mixed case)' $Initial 'SPRING_PROFILES_ACTIVE must be exactly prod' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_PROFILES_ACTIVE' 'Prod'; $td }
  Case 'FEATURE_NF01_ENABLED at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'FEATURE_NF01_ENABLED' 'true'; $td }
  Case 'FEATURE_NF01_ENABLED after bootstrap (steady)' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_NF01_ENABLED' 'false'; $td }
  Case 'PRIVACY_RETENTION_ENABLED after bootstrap (steady)' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PRIVACY_RETENTION_ENABLED' 'true'; $td }
  Case 'INTEGRATION_HUB_PUBLIC_API_ENABLED after bootstrap (steady)' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_PUBLIC_API_ENABLED' 'true'; $td }
  Case 'INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED after bootstrap (steady)' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED' 'false'; $td }
  Case 'APP_FEATURES_NF01_ENABLED at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'APP_FEATURES_NF01_ENABLED' 'true'; $td }
  Case 'APP_FEATURES_NF01_ENABLED after bootstrap' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_FEATURES_NF01_ENABLED' 'true'; $td }
  Case 'app.features.nf02-customer-portal.enabled at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'app.features.nf02-customer-portal.enabled' 'true'; $td }
  Case 'privacy.retention.enabled at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'privacy.retention.enabled' 'true'; $td }
  Case 'integration.hub.public-api.enabled at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'integration.hub.public-api.enabled' 'true'; $td }
  Case 'INTEGRATION_HUB_PUBLICAPI_ENABLED at the first start' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_PUBLICAPI_ENABLED' 'false'; $td }
  Case 'FEATURE_NF01_ENABLED from the secret store' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'FEATURE_NF01_ENABLED'; $td }
  Case 'FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF' 'PRIV-1'; $td }
  Case 'IMPORT_ADMISSION_DECISION_ID in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'IMPORT_ADMISSION_DECISION_ID' 'DO-NF06-2026-001'; $td }
  Case 'IMPORT_ADMISSION_APPROVAL_DIGEST in secrets' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'IMPORT_ADMISSION_APPROVAL_DIGEST'; $td }
  Case 'FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE empty in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE' ''; $td }
  Case 'PRIVACY_APPROVAL_D01_DECISION_ID in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PRIVACY_APPROVAL_D01_DECISION_ID' 'D01-1'; $td }
  Case 'PRIVACY_DSAR_DUE_DAYS in initial' $Initial 'legacy feature switches and retired settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'PRIVACY_DSAR_DUE_DAYS' '30'; $td }
  Case 'PRIVACY_DSAR_PACKAGE_MAX_AGE in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PRIVACY_DSAR_PACKAGE_MAX_AGE' 'P7D'; $td }
  Case 'PRIVACY_DSAR_IDENTITY_RULE_REF in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PRIVACY_DSAR_IDENTITY_RULE_REF' 'SOP-1'; $td }
  Case 'PRIVACY_DSAR_IDENTITY_RULE_REF in secrets' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'PRIVACY_DSAR_IDENTITY_RULE_REF'; $td }
  Case 'INTEGRATION_HUB_INBOUND_DECISION_ID in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_INBOUND_DECISION_ID' 'DG-05-IN-20261201-01'; $td }
  Case 'INTEGRATION_HUB_OUTBOUND_APPROVAL_DIGEST in steady' $SteadyOn 'legacy feature switches and retired settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_OUTBOUND_APPROVAL_DIGEST' ('a' * 64); $td }
  Case 'app_scheduling_enabled from the secret store' $SteadyOn 'settings checked by value must be in environment' {
    $td = New-Steady 'true'; Remove-Env (App $td) 'APP_SCHEDULING_ENABLED'; Add-Secret (App $td) 'app_scheduling_enabled'; $td }
  Case 'MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Set-Env (App $td) 'MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE' '*'; $td }
  Case 'management.endpoint.env.show-values' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'management.endpoint.env.show-values' 'ALWAYS'; $td }
  Case 'APP_SECURITY_BOOTSTRAP_ENABLED after bootstrap' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_SECURITY_BOOTSTRAP_ENABLED' 'true'; $td }
  Case 'scheduler spelt app.scheduling.enabled' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Remove-Env (App $td) 'APP_SCHEDULING_ENABLED'; Set-Env (App $td) 'app.scheduling.enabled' 'true'; $td }
  Case 'SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING' 'true'; $td }
  Case 'SPRING_FLYWAY_ENABLED' $Initial 'spring.flyway settings such as SPRING_FLYWAY_ENABLED must not be set' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_FLYWAY_ENABLED' 'true'; $td }
  Case 'spring.flyway.baseline-on-migrate' $Initial 'spring.flyway settings such as SPRING_FLYWAY_ENABLED must not be set' {
    $td = New-Initial; Set-Env (App $td) 'spring.flyway.baseline-on-migrate' 'true'; $td }
  Case 'clamav volumesFrom ses-manager' $Initial 'clamav must not use volumesFrom' {
    $td = New-Initial; Set-Prop (Scanner $td) 'volumesFrom' @([pscustomobject]@{ sourceContainer = 'ses-manager'; readOnly = $true }); $td }
  Case 'ses-manager volumesFrom clamav' $Initial 'ses-manager must not use volumesFrom' {
    $td = New-Initial; Set-Prop (App $td) 'volumesFrom' @([pscustomobject]@{ sourceContainer = 'clamav' }); $td }
  Case 'SPRING_APPLICATION_JSON from the secret store' $Initial 'SPRING_APPLICATION_JSON must not come from the secret store' {
    $td = New-Initial; Add-Secret (App $td) 'SPRING_APPLICATION_JSON'; $td }
  Case 'spring_application_json in environment' $Initial 'SPRING_APPLICATION_JSON must be spelt exactly' {
    $td = New-Initial; Set-Env (App $td) 'spring_application_json' '{"management":{"endpoints":{"web":{"exposure":{"include":"*"}}}}}'; $td }
  Case 'fingerprint key in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"compliance":{"gate":{"fingerprint-keys":{"default":{"keys":{"v2":"x"}}}}}}'; $td }
  Case 'JAVA_TOOL_OPTIONS -XX:VMOptionsFile' $Initial 'must not read JVM options from a file' {
    $td = New-Initial; Set-Env (App $td) 'JAVA_TOOL_OPTIONS' '-Duser.timezone=Asia/Tokyo -XX:VMOptionsFile=/tmp/jvm.options'; $td }
  Case 'JDK_JAVA_OPTIONS -XX:Flags' $Initial 'must not read JVM options from a file' {
    $td = New-Initial; Set-Env (App $td) 'JDK_JAVA_OPTIONS' '-XX:Flags=/tmp/.hotspotrc'; $td }
  Case 'uploads EFS without IAM authorization' $Initial 'authorizationConfig.iam must be ENABLED' {
    $td = New-Initial; (Vol $td 'uploads').efsVolumeConfiguration.authorizationConfig.iam = 'DISABLED'; $td }
  Case 'privacy-trust EFS without the iam field' $Initial 'authorizationConfig.iam must be ENABLED' {
    $td = New-Initial; $null = (Vol $td 'privacy-trust').efsVolumeConfiguration.authorizationConfig.PSObject.Properties.Remove('iam'); $td }

  # ---- negative cases added for the 12365645 review (P3-3, P3-4)
  Case 'bracket form app.features[nf01].enabled' $Initial 'setting names must consist of letters, digits' {
    $td = New-Initial; Set-Env (App $td) 'app.features[nf01].enabled' 'true'; $td }
  Case 'bracket form in a secret name' $SteadyOn 'setting names must consist of letters, digits' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE[0]'; $td }
  foreach ($n in @('SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_HIKARI_JDBC_URL', 'SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_SSLMODE',
      'spring.datasource.hikari.data-source-properties.sslMode', 'SPRING_DATASOURCE_TYPE', 'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'SPRING_DATASOURCE_HIKARI_DATASOURCECLASSNAME')) {
    $connectionName = $n
    Case "$connectionName in environment (the connection comes from DB_URL only)" $Initial 'the database connection must come from DB_URL only' {
      $td = New-Initial; Set-Env (App $td) $connectionName 'x'; $td }
  }
  Case 'SPRING_DATASOURCE_URL in secrets (the connection comes from DB_URL only)' $SteadyOn 'the database connection must come from DB_URL only' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'SPRING_DATASOURCE_URL'; $td }
  Case 'SPRING_DATASOURCE_PASSWORD in environment' $Initial 'secrets in environment \(use the secret store\)' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_DATASOURCE_PASSWORD' 'plain-text'; $td }
  Case 'APP_BATCH_TOKEN_SECRET in environment' $Initial 'secrets in environment \(use the secret store\)' {
    $td = New-Initial; Set-Env (App $td) 'APP_BATCH_TOKEN_SECRET' 'plain-text'; $td }
  Case 'DB_PASSWORD in environment' $Initial 'secrets in environment \(use the secret store\)' {
    $td = New-Initial; Set-Env (App $td) 'DB_PASSWORD' 'plain-text'; $app = App $td
    Set-Prop $app 'secrets' @($app.secrets | Where-Object { $_.name -ne 'DB_PASSWORD' }); $td }

  # ---- negative cases added for the a232cc12 review (UPLOAD_BASE_PATH of decision A, P3-6)
  Case 'UPLOAD_BASE_PATH missing' $Initial 'operational settings missing: UPLOAD_BASE_PATH' {
    $td = New-Initial; Remove-Env (App $td) 'UPLOAD_BASE_PATH'; $td }
  Case 'UPLOAD_BASE_PATH missing in the template' @() 'operational settings missing: UPLOAD_BASE_PATH' {
    $td = Read-Template; Remove-Env (App $td) 'UPLOAD_BASE_PATH'; $td }
  Case 'UPLOAD_BASE_PATH is the mount root' $SteadyOn 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = New-Steady 'true'; Set-Env (App $td) 'UPLOAD_BASE_PATH' '/app/uploads'; $td }
  Case 'UPLOAD_BASE_PATH in another case' $Initial 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = New-Initial; Set-Env (App $td) 'UPLOAD_BASE_PATH' '/app/uploads/Current'; $td }
  Case 'UPLOAD_BASE_PATH with a trailing slash' $Initial 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = New-Initial; Set-Env (App $td) 'UPLOAD_BASE_PATH' '/app/uploads/current/'; $td }
  Case 'UPLOAD_BASE_PATH with a trailing space' $Initial 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = New-Initial; Set-Env (App $td) 'UPLOAD_BASE_PATH' '/app/uploads/current '; $td }
  Case 'UPLOAD_BASE_PATH in the template with another value' @() 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = Read-Template; Set-Env (App $td) 'UPLOAD_BASE_PATH' './uploads'; $td }
  Case 'upload_base_path in lower case' $Initial 'UPLOAD_BASE_PATH must be exactly /app/uploads/current' {
    $td = New-Initial; Remove-Env (App $td) 'UPLOAD_BASE_PATH'; Set-Env (App $td) 'upload_base_path' '/app/uploads/current'; $td }
  Case 'UPLOAD_BASE_PATH from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'UPLOAD_BASE_PATH'; Add-Secret (App $td) 'UPLOAD_BASE_PATH'; $td }
  Case 'APP_UPLOAD_BASE_PATH overrides the upload root' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'APP_UPLOAD_BASE_PATH' '/app/uploads'; $td }
  Case 'app.upload.base-path in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"upload":{"base-path":"/app/uploads"}}}'; $td }
  Case 'IMPORT_ROW_REFERENCE_HMAC_KEY in environment' $Initial 'names that look like secrets must come from the secret store' {
    $td = New-Initial; Set-Env (App $td) 'IMPORT_ROW_REFERENCE_HMAC_KEY' 'plain-text'; $td }
  Case 'CERTIFICATION_NUMBER_CRYPTO_KEYS_V2 in environment' $SteadyOn 'names that look like secrets must come from the secret store' {
    $td = New-Steady 'true'; Set-Env (App $td) 'CERTIFICATION_NUMBER_CRYPTO_KEYS_V2' 'plain-text'; $td }
  Case 'SMTP_PASSWORD in environment' $Initial 'names that look like secrets must come from the secret store' {
    $td = New-Initial; Set-Env (App $td) 'SMTP_PASSWORD' 'plain-text'; $td }

  # ---- INTEGRATION_HUB_BOUND_TENANT_ID (deploy-runbook 1.0 and SRE-10: the same value from the first start on)
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID given at the first start' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' 'default'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID other than OIDC_TENANT_ID (not compared)' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' 'tenant-a'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID missing in the template' @() 'operational settings missing: INTEGRATION_HUB_BOUND_TENANT_ID' {
    $td = Read-Template; Remove-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID missing at the first start' $Initial 'operational settings missing: INTEGRATION_HUB_BOUND_TENANT_ID' {
    $td = New-Initial; Remove-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID missing after bootstrap (steady)' $SteadyOn 'operational settings missing: INTEGRATION_HUB_BOUND_TENANT_ID' {
    $td = New-Steady 'true'; Remove-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID empty at the first start' $Initial 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' ''; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID blank after bootstrap (steady)' $SteadyOn 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' '  '; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID with a leading space' $Initial 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' ' default'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID with a trailing space' $SteadyOn 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' 'default '; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID with a trailing line feed' $Initial 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' "default`n"; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID of 101 characters' $Initial 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' ('a' * 101); $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID starting with a dot' $SteadyOn 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' '.default'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID of 100 allowed characters' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' ('A0._:-' + ('z' * 94)); $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID in the environment SPRING_APPLICATION_JSON' $SteadyOn 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Steady 'true'; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"INTEGRATION_HUB_BOUND_TENANT_ID":"tenant-x"}'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID placeholder left' $Initial 'placeholders left: ses-manager environment:INTEGRATION_HUB_BOUND_TENANT_ID' {
    $td = New-Initial; Set-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID' 'TENANT_PLACEHOLDER'; $td }
  Case 'INTEGRATION_HUB_BOUND_TENANT_ID from the secret store' $SteadyOn 'settings checked by value must be in environment' {
    $td = New-Steady 'true'; Remove-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; Add-Secret (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; $td }
  Case 'integration_hub_bound_tenant_id in lower case' $Initial 'INTEGRATION_HUB_BOUND_TENANT_ID must be given in environment' {
    $td = New-Initial; Remove-Env (App $td) 'INTEGRATION_HUB_BOUND_TENANT_ID'; Set-Env (App $td) 'integration_hub_bound_tenant_id' 'default'; $td }
  Case 'INTEGRATION_HUB_TOPOLOGY_BOUNDTENANTID (canonical name)' $SteadyOn 'the deployment tenant of the external system integration must be given only as INTEGRATION_HUB_BOUND_TENANT_ID' {
    $td = New-Steady 'true'; Set-Env (App $td) 'INTEGRATION_HUB_TOPOLOGY_BOUNDTENANTID' 'tenant-a'; $td }

  # ---- accepted MFA claim values OIDC_ACCEPTED_MFA_AMR / OIDC_ACCEPTED_MFA_ACR (both optional; deploy-runbook 1.0)
  Case 'OIDC_ACCEPTED_MFA_AMR and OIDC_ACCEPTED_MFA_ACR given' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $app = App $td
    Set-Env $app 'OIDC_ACCEPTED_MFA_AMR' 'mfa, hwk'
    Set-Env $app 'OIDC_ACCEPTED_MFA_ACR' 'http://schemas.openid.net/pape/policies/2007/06/multi-factor'; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR empty with OIDC_ACCEPTED_MFA_ACR given' $Initial 'PASS' {
    $td = New-Initial; $app = App $td; Set-Env $app 'OIDC_ACCEPTED_MFA_AMR' ''; Set-Env $app 'OIDC_ACCEPTED_MFA_ACR' 'urn:example:acr:mfa'; $td }
  Case 'OIDC_ACCEPTED_MFA_ACR empty with the default amr values' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_ACR' ''; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR empty without OIDC_ACCEPTED_MFA_ACR' $Initial 'OIDC_ACCEPTED_MFA_AMR is empty and OIDC_ACCEPTED_MFA_ACR gives no value' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_AMR' ''; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR and OIDC_ACCEPTED_MFA_ACR both empty' $SteadyOn 'OIDC_ACCEPTED_MFA_AMR is empty and OIDC_ACCEPTED_MFA_ACR gives no value' {
    $td = New-Steady 'true'; $app = App $td; Set-Env $app 'OIDC_ACCEPTED_MFA_AMR' ''; Set-Env $app 'OIDC_ACCEPTED_MFA_ACR' ' '; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR with commas and spaces only' $Initial 'OIDC_ACCEPTED_MFA_AMR is empty and OIDC_ACCEPTED_MFA_ACR gives no value' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_AMR' ' , '; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Add-Secret (App $td) 'OIDC_ACCEPTED_MFA_AMR'; $td }
  Case 'OIDC_ACCEPTED_MFA_ACR from the secret store' $SteadyOn 'settings checked by value must be in environment' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'OIDC_ACCEPTED_MFA_ACR'; $td }
  Case 'oidc_accepted_mfa_acr in lower case' $Initial 'the accepted MFA claim values must be spelt exactly' {
    $td = New-Initial; $app = App $td; Set-Env $app 'OIDC_ACCEPTED_MFA_AMR' ''; Set-Env $app 'oidc_accepted_mfa_acr' 'urn:example:acr:mfa'; $td }
  Case 'APP_SECURITY_OIDC_ACCEPTED_MFA_AMR (canonical name)' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'APP_SECURITY_OIDC_ACCEPTED_MFA_AMR' 'pwd'; $td }
  Case 'APP_SECURITY_OIDC_ACCEPTEDMFAACR (canonical name)' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_SECURITY_OIDC_ACCEPTEDMFAACR' 'urn:example:acr:any'; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"OIDC_ACCEPTED_MFA_AMR":"pwd"}'; $td }
  Case 'OIDC_ACCEPTED_MFA_ACR in the environment SPRING_APPLICATION_JSON' $SteadyOn 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Steady 'true'; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"OIDC_ACCEPTED_MFA_ACR":"urn:example:acr:any"}'; $td }
  foreach ($refusedAmr in @('pwd', 'pin', 'kba', 'user', 'rba', 'geo', 'wia')) {
    Case "OIDC_ACCEPTED_MFA_AMR with $refusedAmr" $Initial 'OIDC_ACCEPTED_MFA_AMR holds a value that does not mean multi-factor' {
      $td = New-Initial; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_AMR' "mfa,$refusedAmr"; $td }
  }
  Case 'OIDC_ACCEPTED_MFA_AMR with PWD (upper case and spaces)' $SteadyOn 'OIDC_ACCEPTED_MFA_AMR holds a value that does not mean multi-factor' {
    $td = New-Steady 'true'; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_AMR' ' PWD , mfa'; $td }
  Case 'OIDC_ACCEPTED_MFA_ACR with 0' $Initial 'OIDC_ACCEPTED_MFA_ACR holds a value that does not mean multi-factor' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ACCEPTED_MFA_ACR' 'urn:example:acr:mfa, 0'; $td }
  Case 'OIDC_ACCEPTED_MFA_AMR with every value that can mean multi-factor, OIDC_ACCEPTED_MFA_ACR other than 0' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $app = App $td
    Set-Env $app 'OIDC_ACCEPTED_MFA_AMR' 'mfa,otp,fido,fido2,hwk,swk,sms'
    Set-Env $app 'OIDC_ACCEPTED_MFA_ACR' '1,00,urn:example:acr:0,pwd'; $td }

  # ---- persistent sessions and MFA key rotation (ENT-AUTH-A; deploy-runbook 1.0)
  Case 'PERSISTENT_SESSION_ENABLED=true' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' 'true'; $td }
  Case 'PERSISTENT_SESSION_ENABLED=TRUE (upper case)' $Initial 'PASS' {
    $td = New-Initial; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' 'TRUE'; $td }
  foreach ($disabledSession in @('no', 'off', '0', 'No', 'false ', ' false', 'n', '', 'disabled')) {
    Case "PERSISTENT_SESSION_ENABLED='$disabledSession'" $SteadyOn 'PERSISTENT_SESSION_ENABLED(=false stops the prod start| must be true when it is given)' {
      $td = New-Steady 'true'; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' $disabledSession; $td }
  }
  Case 'persistent_session_enabled=off in lower case' $Initial 'PERSISTENT_SESSION_ENABLED must be true when it is given' {
    $td = New-Initial; Set-Env (App $td) 'persistent_session_enabled' 'off'; $td }
  Case 'PERSISTENT_SESSION_ENABLED=false at the first start' $Initial 'PERSISTENT_SESSION_ENABLED=false stops the prod start' {
    $td = New-Initial; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' 'false'; $td }
  Case 'PERSISTENT_SESSION_ENABLED=FALSE after bootstrap (steady)' $SteadyOn 'PERSISTENT_SESSION_ENABLED=false stops the prod start' {
    $td = New-Steady 'true'; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' 'FALSE'; $td }
  Case 'PERSISTENT_SESSION_ENABLED=false in the template' @() 'PERSISTENT_SESSION_ENABLED=false stops the prod start' {
    $td = Read-Template; Set-Env (App $td) 'PERSISTENT_SESSION_ENABLED' 'false'; $td }
  Case 'PERSISTENT_SESSION_ENABLED from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Add-Secret (App $td) 'PERSISTENT_SESSION_ENABLED'; $td }
  Case 'APP_SECURITY_SESSION_ENABLED (canonical name)' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_SECURITY_SESSION_ENABLED' 'false'; $td }
  Case 'PERSISTENT_SESSION_ENABLED in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"PERSISTENT_SESSION_ENABLED":"false"}'; $td }
  Case 'MFA key rotation: MFA_KEYRING_V2 in secrets, current version v2' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'v2'; $td }
  Case 'MFA key rotation: MFA_KEYRING_V3 in secrets, current version v3' $Initial 'PASS' {
    $td = New-Initial; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Add-Secret $app 'MFA_KEYRING_V3'
    Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'v3'; $td }
  Case 'MFA_KEYRING_V2 in secrets before the switch of the current version' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'MFA_KEYRING_V2'; $td }
  Case 'MFA_KEYRING_V2 in environment' $Initial 'secrets in environment \(use the secret store\): MFA_KEYRING_V2' {
    $td = New-Initial; Set-Env (App $td) 'MFA_KEYRING_V2' ('k' * 40); $td }
  Case 'MFA_KEYRING_V3 in environment' $SteadyOn 'secrets in environment \(use the secret store\): MFA_KEYRING_V3' {
    $td = New-Steady 'true'; Set-Env (App $td) 'MFA_KEYRING_V3' ('k' * 40); $td }
  Case 'MFA_KEYRING_V4 in environment (no such setting, still a secret)' $Initial 'names that look like secrets must come from the secret store' {
    $td = New-Initial; Set-Env (App $td) 'MFA_KEYRING_V4' ('k' * 40); $td }
  Case 'APP_SECURITY_MFA_KEYRING_V2 in secrets (canonical name)' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'APP_SECURITY_MFA_KEYRING_V2'; $td }
  Case 'MFA_KEYRING_V2 in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"MFA_KEYRING_V2":"plain-text"}'; $td }
  Case 'MFA_CURRENT_KEY_VERSION=v2 without MFA_KEYRING_V2' $SteadyOn 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets' {
    $td = New-Steady 'true'; Set-Env (App $td) 'MFA_CURRENT_KEY_VERSION' 'v2'; $td }
  Case 'MFA_CURRENT_KEY_VERSION=v3 with MFA_KEYRING_V2 only' $Initial 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets' {
    $td = New-Initial; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'v3'; $td }
  Case 'MFA_CURRENT_KEY_VERSION=v4 (no key name)' $SteadyOn 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets' {
    $td = New-Steady 'true'; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'v4'; $td }
  Case 'MFA_CURRENT_KEY_VERSION=V2 (upper case)' $Initial 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets' {
    $td = New-Initial; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Set-Env $app 'MFA_CURRENT_KEY_VERSION' 'V2'; $td }
  foreach ($spacedVersion in @(' v2', 'v2 ', ' ', ' v1')) {
    Case "MFA_CURRENT_KEY_VERSION='$spacedVersion' (space around the value)" $SteadyOn 'MFA_CURRENT_KEY_VERSION must be v1, v2 or v3 with its key in secrets' {
      $td = New-Steady 'true'; $app = App $td; Add-Secret $app 'MFA_KEYRING_V2'; Set-Env $app 'MFA_CURRENT_KEY_VERSION' $spacedVersion; $td }
  }
  Case 'MFA_CURRENT_KEY_VERSION empty (the default v1)' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Env (App $td) 'MFA_CURRENT_KEY_VERSION' ''; $td }
  Case 'MFA_CURRENT_KEY_VERSION from the secret store' $SteadyOn 'settings checked by value must be in environment' {
    $td = New-Steady 'true'; Add-Secret (App $td) 'MFA_CURRENT_KEY_VERSION'; $td }

  # ---- backup write quiesce (RB-QUIESCE BWQ-007; deploy-runbook 1.0 rows 31-41, backup-write-quiesce design 12.3)
  Case 'actual, backup quiesce emergency stop with a change ticket' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; Set-Env (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET' 'CHG-1234'; $td }
  Case 'actual, backup quiesce values within range' $Initial 'PASS' {
    $td = New-Initial; $app = App $td
    Set-Env $app 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT' '900s'; Set-Env $app 'BACKUP_QUIESCE_MAX_HOLD_FULL' '4h'
    Set-Env $app 'BACKUP_QUIESCE_POLL_INTERVAL' '500ms'; Set-Env $app 'BACKUP_QUIESCE_RETENTION' '365d'
    Set-Env $app 'BACKUP_QUIESCE_STARTUP_WAIT_MAX' '60s'; $td }
  Case 'actual, longer startup wait with a longer startPeriod' $Initial 'PASS' {
    $td = New-Initial; $app = App $td; Set-Env $app 'BACKUP_QUIESCE_STARTUP_WAIT_MAX' '2m'; $app.healthCheck.startPeriod = 240; $td }
  Case 'BACKUP_QUIESCE_ENABLED missing in the template' @() 'BACKUP_QUIESCE_ENABLED must be given once' {
    $td = Read-Template; Remove-Env (App $td) 'BACKUP_QUIESCE_ENABLED'; $td }
  Case 'BACKUP_QUIESCE_ENABLED missing' $Initial 'BACKUP_QUIESCE_ENABLED must be given once' {
    $td = New-Initial; Remove-Env (App $td) 'BACKUP_QUIESCE_ENABLED'; $td }
  Case 'BACKUP_QUIESCE_ENABLED=false in the template even with a ticket' @() 'the template must state BACKUP_QUIESCE_ENABLED=true' {
    $td = Read-Template; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; Set-Env (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET' 'CHG-1234'; $td }
  Case 'BACKUP_QUIESCE_ENABLED=TRUE (other spelling of the value)' $Initial 'BACKUP_QUIESCE_ENABLED must be true or false' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'TRUE'; $td }
  Case 'emergency stop without a ticket' $SteadyOn 'needs BACKUP_QUIESCE_DISABLED_TICKET in the change-ticket form' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; $td }
  Case 'emergency stop with an empty ticket' $SteadyOn 'needs BACKUP_QUIESCE_DISABLED_TICKET in the change-ticket form' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; Set-Env (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET' ''; $td }
  Case 'emergency stop with a malformed ticket' $SteadyOn 'needs BACKUP_QUIESCE_DISABLED_TICKET in the change-ticket form' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; Set-Env (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET' 'chg-1234'; $td }
  Case 'ticket left with BACKUP_QUIESCE_ENABLED=true' $SteadyOn 'belongs only to BACKUP_QUIESCE_ENABLED=false' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET' 'CHG-1234'; $td }
  Case 'BACKUP_QUIESCE_ENABLED from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'BACKUP_QUIESCE_ENABLED'; Add-Secret (App $td) 'BACKUP_QUIESCE_ENABLED'; $td }
  Case 'BACKUP_QUIESCE_DISABLED_TICKET from the secret store' $SteadyOn 'settings checked by value must be in environment' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BACKUP_QUIESCE_ENABLED' 'false'; Add-Secret (App $td) 'BACKUP_QUIESCE_DISABLED_TICKET'; $td }
  Case 'APP_BACKUP_QUIESCE_ENABLED (canonical name)' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'APP_BACKUP_QUIESCE_ENABLED' 'false'; $td }
  Case 'APP_BACKUPQUIESCE_DISABLEDTICKET (canonical name)' $SteadyOn 'guarded property trees must use the short names' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_BACKUPQUIESCE_DISABLEDTICKET' 'CHG-1234'; $td }
  Case 'app.backup-quiesce.enabled in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"backup-quiesce":{"enabled":false}}}'; $td }
  Case 'backup_quiesce_enabled in lower case' $Initial 'backup quiesce settings must use the documented names' {
    $td = New-Initial; Remove-Env (App $td) 'BACKUP_QUIESCE_ENABLED'; Set-Env (App $td) 'backup_quiesce_enabled' 'true'; $td }
  Case 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT out of range' $Initial 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT must be 30s to 900s' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_MAX_HOLD_CHECKPOINT' '901s'; $td }
  Case 'BACKUP_QUIESCE_DRAIN_TIMEOUT_FULL not shorter than the full hold' $Initial 'BACKUP_QUIESCE_MAX_HOLD_FULL must be 60s to 4h' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_DRAIN_TIMEOUT_FULL' '3600s'; $td }
  Case 'BACKUP_QUIESCE_FENCE_AFTER too close to the heartbeat' $Initial 'must be longer than 13 seconds' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_FENCE_AFTER' '18s'; $td }
  Case 'BACKUP_QUIESCE_POLL_INTERVAL below 200ms' $Initial 'BACKUP_QUIESCE_POLL_INTERVAL must be at least 200ms' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_POLL_INTERVAL' '100ms'; $td }
  Case 'BACKUP_QUIESCE_RETENTION out of range' $Initial 'BACKUP_QUIESCE_RETENTION must be 1d to 365d' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_RETENTION' '400d'; $td }
  Case 'BACKUP_QUIESCE_STARTUP_WAIT_MAX out of range' $Initial 'BACKUP_QUIESCE_STARTUP_WAIT_MAX must be 10s to 120s' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_STARTUP_WAIT_MAX' '5s'; $td }
  Case 'BACKUP_QUIESCE_MAX_HOLD_FULL without a unit' $Initial 'must be a whole number with a unit' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_MAX_HOLD_FULL' '3600'; $td }
  Case 'startPeriod shorter than the startup wait + 120 s' $Initial 'startPeriod must be at least BACKUP_QUIESCE_STARTUP_WAIT_MAX \+ 120' {
    $td = New-Initial; (App $td).healthCheck.startPeriod = 120; $td }
  Case 'startPeriod too short for a longer startup wait' $Initial 'startPeriod must be at least BACKUP_QUIESCE_STARTUP_WAIT_MAX \+ 120' {
    $td = New-Initial; Set-Env (App $td) 'BACKUP_QUIESCE_STARTUP_WAIT_MAX' '120s'; $td }
  Case 'stopTimeout missing in the template' @() 'stopTimeout must be at least SHUTDOWN_TIMEOUT \+ 60' {
    $td = Read-Template; $null = (App $td).PSObject.Properties.Remove('stopTimeout'); $td }
  Case 'stopTimeout too short' $Initial 'stopTimeout must be at least SHUTDOWN_TIMEOUT \+ 60' {
    $td = New-Initial; (App $td).stopTimeout = 60; $td }
  Case 'stopTimeout too short for a longer SHUTDOWN_TIMEOUT' $Initial 'stopTimeout must be at least SHUTDOWN_TIMEOUT \+ 60' {
    $td = New-Initial; Set-Env (App $td) 'SHUTDOWN_TIMEOUT' '61s'; $td }
  Case 'SHUTDOWN_TIMEOUT from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'SHUTDOWN_TIMEOUT'; Add-Secret (App $td) 'SHUTDOWN_TIMEOUT'; $td }
  Case 'SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE replaces SHUTDOWN_TIMEOUT' $Initial 'guarded property trees must use the short names' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE' '100s'; $td }

  # ---- feature enablement (FE-A08, feature-enablement-console design section 10, deploy-runbook 1.0 row 42)
  Case 'feature enablement master switch false (emergency stop, first start after a restore)' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_ENABLEMENT_ALLOWED' 'false'; $td }
  Case 'FEATURE_ENABLEMENT_ALLOWED from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'FEATURE_ENABLEMENT_ALLOWED'; Add-Secret (App $td) 'FEATURE_ENABLEMENT_ALLOWED'; $td }
  Case 'FEATURE_ENABLEMENT_ALLOWED missing' $Initial 'FEATURE_ENABLEMENT_ALLOWED missing' {
    $td = New-Initial; Remove-Env (App $td) 'FEATURE_ENABLEMENT_ALLOWED'; $td }
  Case 'FEATURE_ENABLEMENT_ALLOWED=yes' $Initial 'FEATURE_ENABLEMENT_ALLOWED must be exactly true or false' {
    $td = New-Initial; Set-Env (App $td) 'FEATURE_ENABLEMENT_ALLOWED' 'yes'; $td }
  Case 'FEATURE_ENABLEMENT_ALLOWED=TRUE (upper case)' $SteadyOn 'FEATURE_ENABLEMENT_ALLOWED must be exactly true or false' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_ENABLEMENT_ALLOWED' 'TRUE'; $td }
  Case 'APP_FEATURE_ENABLEMENT_MAX_STALENESS override' $SteadyOn 'feature-enablement operational settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_FEATURE_ENABLEMENT_MAX_STALENESS' 'PT300S'; $td }
  Case 'app.feature-enablement.source override' $Initial 'feature-enablement operational settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'app.feature-enablement.source' 'properties'; $td }
  Case 'FEATURE_ENABLEMENT_EVALUATION_INTERVAL override' $SteadyOn 'feature-enablement operational settings must not be set' {
    $td = New-Steady 'true'; Set-Env (App $td) 'FEATURE_ENABLEMENT_EVALUATION_INTERVAL' 'PT60M'; $td }
  Case 'APP_FEATURE_ENABLEMENT_ALLOWED (canonical name of the switch)' $Initial 'feature-enablement operational settings must not be set' {
    $td = New-Initial; Set-Env (App $td) 'APP_FEATURE_ENABLEMENT_ALLOWED' 'true'; $td }
  Case 'app.feature-enablement in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"feature-enablement":{"max-staleness":"PT300S"}}}'; $td }
  Case 'FEATURE_ENABLEMENT_ALLOWED in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"FEATURE_ENABLEMENT_ALLOWED":"true"}'; $td }
  Case 'app.features legacy switch in SPRING_APPLICATION_JSON (A2 N2)' $SteadyOn 'legacy feature switches and retired settings must not be set in SPRING_APPLICATION_JSON' {
    $td = New-Steady 'true'; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"features":{"nf01-dual-confirmation":{"enabled":true}}}}'; $td }
  Case 'app.features non-legacy key in SPRING_APPLICATION_JSON (A2 N2)' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"features":{"other":"x"}}}'; $td }
  Case 'app.import-center.admission in SPRING_APPLICATION_JSON' $SteadyOn 'legacy feature switches and retired settings must not be set in SPRING_APPLICATION_JSON' {
    $td = New-Steady 'true'; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"app":{"import-center":{"admission":{"decision-id":"DO-NF06-2026-001"}}}}'; $td }
  Case 'privacy-trust mounted at /app/config (A2 N1)' $Initial 'privacy-trust must not mount at /, /app, /app/config' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/config'; $td }
  Case 'privacy-trust mounted under /app/config/sub (A2 N1)' $SteadyOn 'privacy-trust must not mount at /, /app, /app/config' {
    $td = New-Steady 'true'; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/config/trust'; $td }
  Case 'privacy-trust mounted at /app (A2 N1)' $Initial 'privacy-trust must not mount at /, /app, /app/config' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app'; $td }
  # recheck fe-e-code P3-1: the remaining spellings and entrances of the same hole
  Case 'privacy-trust mounted at /' $Initial 'must mount privacy-trust read-only at an absolute path' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/'; $td }
  Case 'privacy-trust mounted at /app/config/ (trailing slash)' $SteadyOn 'privacy-trust must not mount at /, /app, /app/config' {
    $td = New-Steady 'true'; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/config/'; $td }
  Case 'privacy-trust mounted under /app/uploads' $Initial 'privacy-trust must not mount at /, /app, /app/config' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/uploads/trust'; $td }
  Case 'privacy-trust mounted at /app//config (double slash)' $Initial 'containerPath must be an absolute path in normal form' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app//config'; $td }
  Case 'privacy-trust mounted at /app/./config (dot segment)' $SteadyOn 'containerPath must be an absolute path in normal form' {
    $td = New-Steady 'true'; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/./config'; $td }
  Case 'privacy-trust mounted at /app/privacy-trust/../config (parent segment)' $Initial 'containerPath must be an absolute path in normal form' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'privacy-trust' })[0]).containerPath = '/app/privacy-trust/../config'; $td }
  Case 'tmp volume mounted at /app/config (not only privacy-trust)' $Initial 'ses-manager mount tmp must not mount at /, /app or /app/config' {
    $td = New-Initial; (@((App $td).mountPoints | Where-Object { $_.sourceVolume -eq 'tmp' })[0]).containerPath = '/app/config'; $td }
  Case 'extra volume mounted under /app/config' $SteadyOn 'ses-manager mount extra must not mount at /, /app or /app/config' {
    $td = New-Steady 'true'; $app = App $td
    Set-Prop $td 'volumes' (@($td.volumes) + [pscustomobject]@{ name = 'extra' })
    Set-Prop $app 'mountPoints' (@($app.mountPoints) + [pscustomobject]@{ sourceVolume = 'extra'; containerPath = '/app/config/extra'; readOnly = $true }); $td }
  Case 'ses-manager workingDirectory override' $Initial 'ses-manager must keep the image working directory' {
    $td = New-Initial; Set-Prop (App $td) 'workingDirectory' '/app/privacy-trust'; $td }
  # recheck fe-e-code P3-3: names that hit only the wildcard of Test-LegacyKey (not in either array), in both phases
  Case 'FEATURE_NF99_ENABLED (wildcard only)' $Initial 'legacy feature switches and retired settings must not be set in any phase' {
    $td = New-Initial; Set-Env (App $td) 'FEATURE_NF99_ENABLED' 'true'; $td }
  Case 'APP_FEATURES_NF05_INBOUND_ENABLED (wildcard only)' $SteadyOn 'legacy feature switches and retired settings must not be set in any phase' {
    $td = New-Steady 'true'; Set-Env (App $td) 'APP_FEATURES_NF05_INBOUND_ENABLED' 'false'; $td }
  Case 'FEATURE_NF07_RETENTION_ENABLED from the secret store (wildcard only)' $Initial 'legacy feature switches and retired settings must not be set in any phase' {
    $td = New-Initial; Add-Secret (App $td) 'FEATURE_NF07_RETENTION_ENABLED'; $td }

  # ---- login mode, break-glass name and emergency entry (ENT-AUTH-F1; deploy-runbook 1.0 rows 15 and 43-45, 5.4)
  Case 'local login template as is (-Mode Template)' @() 'PASS' { $LocalTemplatePath }
  Case 'local login, actual first start' $Initial 'PASS' { New-Initial $LocalTemplatePath }
  Case 'local login, steady with the emergency entry' $SteadyOn 'PASS' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Emergency (App $td) 2; $td }
  Case 'oidc login, steady with the emergency entry' $SteadyOn 'PASS' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 3.5 'INC#2026/12-01'; $td }
  Case 'LOGIN_MODE missing' $Initial 'LOGIN_MODE must be given once in environment as exactly OIDC or LOCAL' {
    $td = New-Initial; Remove-Env (App $td) 'LOGIN_MODE'; $td }
  Case 'LOGIN_MODE missing in the local template' @() 'LOGIN_MODE must be given once in environment as exactly OIDC or LOCAL' {
    $td = Read-Template $LocalTemplatePath; Remove-Env (App $td) 'LOGIN_MODE'; $td }
  Case 'LOGIN_MODE in lower case' $Initial 'LOGIN_MODE must be given once in environment as exactly OIDC or LOCAL' {
    $td = New-Initial $LocalTemplatePath; Set-Env (App $td) 'LOGIN_MODE' 'local'; $td }
  Case 'LOGIN_MODE with a space' $SteadyOn 'LOGIN_MODE must be given once in environment as exactly OIDC or LOCAL' {
    $td = New-Steady 'true'; Set-Env (App $td) 'LOGIN_MODE' 'OIDC '; $td }
  Case 'LOGIN_MODE as a secret' $Initial 'settings checked by value must be in environment, not secrets: LOGIN_MODE' {
    $td = New-Initial; Remove-Env (App $td) 'LOGIN_MODE'; Add-Secret (App $td) 'LOGIN_MODE'; $td }
  Case 'LOGIN_MODE in SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"LOGIN_MODE":"LOCAL"}'; $td }
  Case 'OIDC_ENABLED given with LOGIN_MODE=OIDC' $Initial 'OIDC_ENABLED and LOCAL_LOGIN_ENABLED follow LOGIN_MODE' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ENABLED' 'true'; $td }
  Case 'LOCAL_LOGIN_ENABLED given with LOGIN_MODE=LOCAL' $SteadyOn 'OIDC_ENABLED and LOCAL_LOGIN_ENABLED follow LOGIN_MODE' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Env (App $td) 'LOCAL_LOGIN_ENABLED' 'true'; $td }
  Case 'local_login_enabled in another spelling' $Initial 'OIDC_ENABLED and LOCAL_LOGIN_ENABLED follow LOGIN_MODE' {
    $td = New-Initial $LocalTemplatePath; Set-Env (App $td) 'local_login_enabled' 'false'; $td }
  Case 'OIDC_ISSUER_URI left with LOGIN_MODE=LOCAL' $Initial 'LOGIN_MODE=LOCAL keeps no OIDC setting other than OIDC_TENANT_ID' {
    $td = New-Initial $LocalTemplatePath; Set-Env (App $td) 'OIDC_ISSUER_URI' 'https://idp.example.invalid/issuer'; $td }
  Case 'OIDC_CLIENT_SECRET left in secrets with LOGIN_MODE=LOCAL' $SteadyOn 'LOGIN_MODE=LOCAL keeps no OIDC setting other than OIDC_TENANT_ID' {
    $td = New-Steady 'true' $LocalTemplatePath; Add-Secret (App $td) 'OIDC_CLIENT_SECRET'; $td }
  Case 'IdP settings missing with LOGIN_MODE=OIDC' $Initial 'prod startup settings missing: OIDC_ISSUER_URI' {
    $td = New-Initial; Remove-Env (App $td) 'OIDC_ISSUER_URI'; $td }
  Case 'two break-glass names after bootstrap' $SteadyOn 'BREAK_GLASS_USERNAMES must hold exactly one name' {
    $td = New-Steady 'true'; Set-Env (App $td) 'BREAK_GLASS_USERNAMES' 'bg-emergency1,bg-emergency2'; $td }
  Case 'admin as the break-glass name after bootstrap' $SteadyOn 'not the bootstrap account admin' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Env (App $td) 'BREAK_GLASS_USERNAMES' 'Admin'; $td }
  Case 'emergency deadline without a ticket' $SteadyOn 'EMERGENCY_ACCESS_EXPIRES_AT and EMERGENCY_ACCESS_TICKET go together' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 2; Remove-Env (App $td) 'EMERGENCY_ACCESS_TICKET'; $td }
  Case 'emergency ticket without a deadline' $SteadyOn 'EMERGENCY_ACCESS_EXPIRES_AT and EMERGENCY_ACCESS_TICKET go together' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Emergency (App $td) 2; Set-Env (App $td) 'EMERGENCY_ACCESS_EXPIRES_AT' ''; $td }
  Case 'emergency entry at the first start' $Initial 'the emergency entry does not open with the first bootstrap start' {
    $td = New-Initial $LocalTemplatePath; Set-Emergency (App $td) 2; $td }
  Case 'emergency deadline 5 hours ahead' $SteadyOn 'must be within 4 hours of the start' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 5; $td }
  Case 'emergency deadline already past' $SteadyOn 'EMERGENCY_ACCESS_EXPIRES_AT is already past' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Emergency (App $td) -1; $td }
  Case 'emergency deadline in UTC' $SteadyOn 'must be Japan time with \+09:00' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 2
    Set-Env (App $td) 'EMERGENCY_ACCESS_EXPIRES_AT' ([DateTimeOffset]::UtcNow.AddHours(2).ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", [System.Globalization.CultureInfo]::InvariantCulture)); $td }
  Case 'emergency ticket with a space' $SteadyOn 'EMERGENCY_ACCESS_TICKET must be 3 to 54 characters' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 2 'SEC 2026'; $td }
  Case 'emergency ticket of 54 characters (the longest the incident key holds)' $SteadyOn 'PASS' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Emergency (App $td) 2 ('T' * 54); $td }
  Case 'emergency ticket of 55 characters' $SteadyOn 'EMERGENCY_ACCESS_TICKET must be 3 to 54 characters' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 2 ('T' * 55); $td }
  Case 'emergency ticket too short' $SteadyOn 'EMERGENCY_ACCESS_TICKET must be 3 to 54 characters' {
    $td = New-Steady 'true' $LocalTemplatePath; Set-Emergency (App $td) 2 'ab'; $td }
  Case 'emergency deadline as a secret' $SteadyOn 'settings checked by value must be in environment, not secrets: EMERGENCY_ACCESS_EXPIRES_AT' {
    $td = New-Steady 'true'; Set-Emergency (App $td) 2; Remove-Env (App $td) 'EMERGENCY_ACCESS_EXPIRES_AT'
    Add-Secret (App $td) 'EMERGENCY_ACCESS_EXPIRES_AT'; $td }

  # ---- negative cases kept from earlier rounds
  Case 'profile prod,dev' $Initial 'SPRING_PROFILES_ACTIVE must be exactly prod' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_PROFILES_ACTIVE' 'prod,dev'; $td }
  Case 'SPRING_CONFIG_IMPORT' $Initial 'extra profile or configuration sources' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_CONFIG_IMPORT' 'optional:file:/tmp/x.yml'; $td }
  Case 'app command override' $Initial 'ses-manager must keep the image command' {
    $td = New-Initial; Set-Prop (App $td) 'command' @('--app.scheduling.enabled=true'); $td }
  Case 'environmentFiles' $Initial 'must not use environmentFiles' {
    $td = New-Initial; Set-Prop (App $td) 'environmentFiles' @([pscustomobject]@{ value = 'arn:aws:s3:::bucket/app.env'; type = 's3' }); $td }
  Case 'quoted -D in JAVA_TOOL_OPTIONS' $Initial 'system properties other than user.timezone' {
    $td = New-Initial; Set-Env (App $td) 'JAVA_TOOL_OPTIONS' '-Duser.timezone=Asia/Tokyo "-Dapp.scheduling.enabled=true"'; $td }
  Case '@argfile in JDK_JAVA_OPTIONS' $Initial 'must not read an @argfile' {
    $td = New-Initial; Set-Env (App $td) 'JDK_JAVA_OPTIONS' '@/tmp/jvm.args'; $td }
  Case 'management in the environment SPRING_APPLICATION_JSON' $Initial 'SPRING_APPLICATION_JSON sets guarded properties' {
    $td = New-Initial; Set-Env (App $td) 'SPRING_APPLICATION_JSON' '{"management":{"server":{"port":9090}}}'; $td }
  Case 'APP_SCHEDULING_ENABLED from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'APP_SCHEDULING_ENABLED'; Add-Secret (App $td) 'APP_SCHEDULING_ENABLED'; $td }
  Case 'clamav writable root filesystem' $Initial 'clamav must run with a read-only root filesystem' {
    $td = New-Initial; (Scanner $td).readonlyRootFilesystem = $false; $td }
  Case 'clamav with a secret' $Initial 'clamav must not receive secrets' {
    $td = New-Initial; Add-Secret (Scanner $td) 'CLAMAV_TOKEN'; $td }
  Case 'clamav mounts uploads' $Initial 'clamav may mount only its own' {
    $td = New-Initial; $scan = Scanner $td
    Set-Prop $scan 'mountPoints' (@($scan.mountPoints) + [pscustomobject]@{ sourceVolume = 'uploads'; containerPath = '/scan'; readOnly = $true }); $td }
  Case 'clamav publishes a port' $Initial 'clamav must not publish a port' {
    $td = New-Initial; Set-Prop (Scanner $td) 'portMappings' @([pscustomobject]@{ containerPort = 3310; protocol = 'tcp' }); $td }
  Case 'steady enabled with the scheduler false' $SteadyOn 'must be true or unset' { New-Steady 'false' }
  Case 'steady disabled with the scheduler unset' $SteadyOff 'APP_SCHEDULING_ENABLED=false expected' {
    $td = New-Steady 'false'; Remove-Env (App $td) 'APP_SCHEDULING_ENABLED'; $td }
  Case 'bootstrap expiry more than 24 hours ahead' $Initial 'more than 24 hours ahead' {
    $td = New-Initial
    Set-Env (App $td) 'SECURITY_BOOTSTRAP_EXPIRES_AT' ([DateTimeOffset]::Now.AddHours(30).ToString("yyyy-MM-dd'T'HH:mm:sszzz", [System.Globalization.CultureInfo]::InvariantCulture)); $td }
  Case 'same setting in environment and secrets (other spelling)' $Initial 'settings given more than once' {
    $td = New-Initial; Add-Secret (App $td) 'trusted_proxies'; $td }
  Case 'openai-compatible AI provider with the three settings empty' $Initial 'AI_PROVIDER=openai-compatible needs AI_API_URL, AI_ALLOWED_HOST and AI_MODEL' {
    $td = New-Initial; Set-Env (App $td) 'AI_PROVIDER' 'openai-compatible'; $td }
  Case 'openai-compatible AI provider with the model missing' $Initial 'AI_PROVIDER=openai-compatible needs .* missing AI_MODEL' {
    $td = New-Initial; $app = App $td
    Set-Env $app 'AI_PROVIDER' 'openai-compatible'
    Set-Env $app 'AI_API_URL' 'https://ai.example.invalid/v1/chat/completions'
    Set-Env $app 'AI_ALLOWED_HOST' 'ai.example.invalid'; Remove-Env $app 'AI_MODEL'; $td }
  Case 'openai-compatible AI provider with all three settings and the key in secrets' $Initial 'PASS' {
    $td = New-Initial; $app = App $td
    Set-Env $app 'AI_PROVIDER' 'openai-compatible'
    Set-Env $app 'AI_API_URL' 'https://ai.example.invalid/v1/chat/completions'
    Set-Env $app 'AI_ALLOWED_HOST' 'ai.example.invalid'; Set-Env $app 'AI_MODEL' 'model-1'
    Add-Secret $app 'AI_API_KEY'; $td }
  Case 'AI_API_KEY in environment' $Initial 'names that look like secrets must come from the secret store' {
    $td = New-Initial; Set-Env (App $td) 'AI_API_KEY' 'x'; $td }
  Case 'AI_ALLOWED_HOST from the secret store' $Initial 'settings checked by value must be in environment' {
    $td = New-Initial; Remove-Env (App $td) 'AI_ALLOWED_HOST'; Add-Secret (App $td) 'AI_ALLOWED_HOST'; $td }
  Case 'placeholder left' $Initial 'placeholders left' {
    $td = New-Initial; Set-Env (App $td) 'OIDC_ISSUER_URI' 'OIDC_ISSUER_URI_PLACEHOLDER'; $td }
  Case 'image by tag' $Initial 'must be pinned by a registry digest' {
    $td = New-Initial; (App $td).image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-manager-pro:latest'; $td }
  Case 'privacy-trust on the uploads access point' $Initial 'privacy-trust must use its own EFS access point' {
    $td = New-Initial; (Vol $td 'privacy-trust').efsVolumeConfiguration.authorizationConfig.accessPointId = 'fsap-0123456789abcdef0'; $td }
  Case 'template secret in the parameter store' @() 'must be references to a JSON key of a Secrets Manager secret' {
    $td = Read-Template
    @((App $td).secrets | Where-Object { $_.name -eq 'SESSION_HASH_KEY' })[0].valueFrom = 'arn:aws:ssm:ap-northeast-1:ACCOUNT_ID:parameter/ses/prod/SESSION_HASH_KEY'; $td }
  Case 'template secret without a JSON key' @() 'must be references to a JSON key of a Secrets Manager secret' {
    $td = Read-Template
    @((App $td).secrets | Where-Object { $_.name -eq 'MFA_ENCRYPTION_KEY' })[0].valueFrom = 'arn:aws:secretsmanager:ap-northeast-1:ACCOUNT_ID:secret:ses/prod/app'; $td }
  Case 'a real definition may keep a secret in the parameter store' $Initial 'PASS' {
    $td = New-Initial
    @((App $td).secrets | Where-Object { $_.name -eq 'SESSION_HASH_KEY' })[0].valueFrom = 'arn:aws:ssm:ap-northeast-1:123456789012:parameter/ses/prod/SESSION_HASH_KEY'; $td }
  Case 'template with an uploads rootDirectory (the inline EFS rule)' @() 'invalid EFS rootDirectory with accessPointId' {
    $td = Read-Template; Set-Prop (Vol $td 'uploads').efsVolumeConfiguration 'rootDirectory' '/ses-manager/uploads'; $td }
} finally {
  Remove-Item $Work -Recurse -Force -ErrorAction SilentlyContinue
}

$Results | ForEach-Object { Write-Host $_ }
$total = $Results.Count
Write-Host ("validator self-test on PowerShell {0} ({1}): {2} cases, {3} mismatched" -f $PSVersionTable.PSVersion, $PSVersionTable.PSEdition, $total, $script:Mismatch)
if ($total -eq 0) { Write-Host 'no case matched -Filter'; exit 2 }
if ($script:Mismatch -gt 0) { exit 1 }
exit 0
