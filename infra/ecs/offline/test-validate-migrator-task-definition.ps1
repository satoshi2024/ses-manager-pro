#Requires -Version 5.1
# Positive and negative cases for validate-migrator-task-definition.ps1 - no AWS API, no Docker.
#
# Each case derives a task definition from the repository template, writes it to a new directory under the system temp directory and
# runs the validator on it in a child process of the same PowerShell. A positive case must exit 0; a negative case must exit non-zero
# with a FAIL line that matches the expected message. Nothing is written inside the repository.
#
# CI runs this with pwsh on Linux (release-artifact-guard). After changing the validator, run it under both Windows hosts too:
#   pwsh -NoProfile -File infra/ecs/offline/test-validate-migrator-task-definition.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File infra/ecs/offline/test-validate-migrator-task-definition.ps1
param([string]$Filter = '')

$ErrorActionPreference = 'Stop'
$Validator = (Resolve-Path (Join-Path $PSScriptRoot 'validate-migrator-task-definition.ps1')).Path
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '..\task-definition.migrator.json')).Path
$Self = (Get-Process -Id $PID).Path
$Utf8 = New-Object System.Text.UTF8Encoding $false
$Work = Join-Path ([System.IO.Path]::GetTempPath()) ('ses-migrator-td-selftest-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$script:Count = 0
$script:Failed = New-Object System.Collections.Generic.List[string]

function Read-Template { return ([System.IO.File]::ReadAllText($TemplatePath) | ConvertFrom-Json) }
function App($td) { @($td.containerDefinitions)[0] }
function Set-Prop($obj, [string]$name, $value) { $obj | Add-Member -NotePropertyName $name -NotePropertyValue $value -Force }
function Set-Env($td, [string]$name, [string]$value) {
  $cd = App $td
  $rest = @($cd.environment | Where-Object { $_.name -cne $name })
  Set-Prop $cd 'environment' ($rest + [pscustomobject]@{ name = $name; value = $value })
}
function Remove-Env($td, [string]$name) { $cd = App $td; Set-Prop $cd 'environment' @($cd.environment | Where-Object { $_.name -cne $name }) }
function Add-Secret($td, [string]$name) {
  $cd = App $td
  $arn = "arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses/prod/x:${name}::"
  Set-Prop $cd 'secrets' (@($cd.secrets) + [pscustomobject]@{ name = $name; valueFrom = $arn })
}
function Remove-Secret($td, [string]$name) { $cd = App $td; Set-Prop $cd 'secrets' @($cd.secrets | Where-Object { $_.name -cne $name }) }
function Set-Command($td, [string[]]$words) { Set-Prop (App $td) 'command' $words }

# The template with real-looking values: passes -Mode Actual.
function New-Actual {
  $td = Read-Template
  foreach ($note in @('_usage', '_commandExamples')) { $null = $td.PSObject.Properties.Remove($note) }
  $td.executionRoleArn = 'arn:aws:iam::123456789012:role/sesMigratorExecutionRole'
  $cd = App $td
  $cd.image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-manager-migrator@sha256:' + ('a' * 64)
  foreach ($s in @($cd.secrets)) { $s.valueFrom = ([string]$s.valueFrom).Replace('ACCOUNT_ID', '123456789012') }
  Set-Env $td 'EXPECTED_DB_HOST' 'ses-db.abc.ap-northeast-1.rds.amazonaws.com'
  Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo'
  return $td
}
function New-Journal {
  $td = New-Actual
  Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'
  Set-Env $td 'EXPECTED_SCHEMA' 'privacy_journal'
  Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/privacy_journal?sslMode=VERIFY_IDENTITY'
  return $td
}

function Invoke-Validator($td, [string]$mode, [string]$purpose) {
  $file = Join-Path $Work ("td-$($script:Count).json")
  [System.IO.File]::WriteAllText($file, ($td | ConvertTo-Json -Depth 32), $Utf8)
  $arguments = @('-NoProfile')
  if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
  $arguments += @('-File', $Validator, '-Mode', $mode, '-Purpose', $purpose, '-TaskDefinitionPath', $file)
  $output = & $Self @arguments 2>&1 | Out-String
  return [pscustomobject]@{ Exit = $LASTEXITCODE; Output = $output }
}
function Pass([string]$name, $td, [string]$mode = 'Actual', [string]$purpose = 'Application') {
  if ($Filter -and $name -notlike "*$Filter*") { return }
  $script:Count++
  $r = Invoke-Validator $td $mode $purpose
  if ($r.Exit -ne 0) { $script:Failed.Add("$name`: expected PASS, exit $($r.Exit)`n$($r.Output)") }
}
function Refuse([string]$name, [string]$message, [scriptblock]$change, [string]$mode = 'Actual', [string]$purpose = 'Application') {
  if ($Filter -and $name -notlike "*$Filter*") { return }
  $script:Count++
  $td = if ($mode -eq 'Template') { Read-Template } elseif ($purpose -eq 'Journal') { New-Journal } else { New-Actual }
  & $change $td
  $r = Invoke-Validator $td $mode $purpose
  $failLine = @($r.Output -split "`r?`n" | Where-Object { $_.StartsWith('FAIL ') })
  if ($r.Exit -eq 0 -or $failLine.Count -ne 1 -or $failLine[0] -notmatch [regex]::Escape($message)) {
    $script:Failed.Add("$name`: expected FAIL '$message', exit $($r.Exit)`n$($r.Output)")
  }
}

try {
  # ---- positive
  Pass 'template' (Read-Template) 'Template'
  Pass 'actual' (New-Actual)
  Pass 'journal' (New-Journal) 'Actual' 'Journal'
  foreach ($words in @(@('help'), @('migrate', '--mode=fresh'), @('migrate', '--mode=upgrade', '--from-version=74.3'), @('verify', '--mode=upgrade'))) {
    $td = New-Actual; Set-Command $td $words; Pass "command $($words -join ' ')" $td
  }
  $td = New-Actual; Set-Command $td @('migrate', '--mode=fresh', '--app-user=ses_app'); Add-Secret $td 'APP_DB_PASSWORD'; Pass 'command with the app user' $td
  $td = New-Actual; Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'; Set-Command $td @('migrate', '--mode=upgrade', '--from-version=203'); Pass 'upgrade without the initial password' $td
  $td = New-Actual; Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'; Add-Secret $td 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH'; Set-Command $td @('migrate', '--mode=fresh'); Pass 'initial password as a hash' $td
  $td = New-Actual; Set-Env $td 'SES_MIGRATOR_IMAGE_DIGEST' ('sha256:' + ('a' * 64)); Pass 'image digest' $td
  $td = New-Journal; Set-Command $td @('journal', 'migrate', '--mode=fresh', '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562'); Pass 'journal migrate' $td 'Actual' 'Journal'
  $td = [pscustomobject]@{ taskDefinition = (New-Actual) }; Pass 'describe-task-definition output' $td
  $td = New-Actual; Set-Prop (App $td) 'portMappings' @(); Set-Prop (App $td) 'privileged' $false; Set-Prop (App $td) 'entryPoint' @(); Pass 'empty values filled in by describe-task-definition' $td

  # ---- negative: the task
  Refuse 'placeholder' 'a placeholder remains' { param($td) Set-Env $td 'EXPECTED_DB_HOST' 'DB_HOST_PLACEHOLDER' }
  Refuse 'notes' 'remove the note fields' { param($td) Set-Prop $td '_usage' 'x' }
  Refuse 'network mode' 'networkMode must be awsvpc' { param($td) $td.networkMode = 'bridge' }
  Refuse 'compatibility' 'must contain FARGATE' { param($td) $td.requiresCompatibilities = @('EC2') }
  Refuse 'platform' 'runtimePlatform must be' { param($td) $td.runtimePlatform.cpuArchitecture = 'ARM64' }
  Refuse 'task cpu' 'task cpu must be' { param($td) $td.cpu = '256' }
  Refuse 'task cpu and memory' 'task cpu 2048 needs' { param($td) $td.cpu = '2048' }
  Refuse 'task role' 'taskRoleArn must not be set' { param($td) Set-Prop $td 'taskRoleArn' 'arn:aws:iam::123456789012:role/x' }
  Refuse 'execution role missing' 'executionRoleArn is required' { param($td) $null = $td.PSObject.Properties.Remove('executionRoleArn') }
  Refuse 'execution role of the app' 'must not be the execution role of the app' { param($td) $td.executionRoleArn = 'arn:aws:iam::123456789012:role/ecsTaskExecutionRole' }
  Refuse 'pid mode' 'task pidMode must not be set' { param($td) Set-Prop $td 'pidMode' 'task' }

  # ---- negative: the container
  Refuse 'second container' 'exactly one container' { param($td) $td.containerDefinitions = @($td.containerDefinitions) + @([pscustomobject]@{ name = 'x'; image = 'y' }) }
  Refuse 'container name' 'exactly one container' { param($td) (App $td).name = 'ses-manager' }
  Refuse 'image tag' 'pinned by @sha256' { param($td) (App $td).image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-manager-migrator:latest' }
  Refuse 'image outside ECR' 'pinned by @sha256' { param($td) (App $td).image = 'docker.io/x/y@sha256:' + ('a' * 64) }
  Refuse 'template image' 'the template image' { param($td) (App $td).image = 'x@sha256:' + ('a' * 64) } 'Template'
  Refuse 'essential' 'essential must be true' { param($td) (App $td).essential = $false }
  Refuse 'writable root' 'readonlyRootFilesystem must be true' { param($td) (App $td).readonlyRootFilesystem = $false }
  Refuse 'init process' 'initProcessEnabled must be true' { param($td) (App $td).linuxParameters.initProcessEnabled = $false }
  Refuse 'stop timeout' 'stopTimeout must be 120' { param($td) (App $td).stopTimeout = 30 }
  Refuse 'container memory' 'container memory must be' { param($td) (App $td).memory = 256 }
  Refuse 'entry point' 'container entryPoint must not be set' { param($td) Set-Prop (App $td) 'entryPoint' @('java', '-Dx=y') }
  Refuse 'port' 'container portMappings must not be set' { param($td) Set-Prop (App $td) 'portMappings' @([pscustomobject]@{ containerPort = 8080 }) }
  Refuse 'health check' 'container healthCheck must not be set' { param($td) Set-Prop (App $td) 'healthCheck' ([pscustomobject]@{ command = @('CMD', 'true') }) }
  Refuse 'user' 'container user must not be set' { param($td) Set-Prop (App $td) 'user' '0' }
  Refuse 'environment files' 'container environmentFiles must not be set' { param($td) Set-Prop (App $td) 'environmentFiles' @([pscustomobject]@{ value = 'x'; type = 's3' }) }
  Refuse 'restart policy' 'container restartPolicy must not be set' { param($td) Set-Prop (App $td) 'restartPolicy' ([pscustomobject]@{ enabled = $true }) }
  Refuse 'capability' 'capabilities.add must not be set' { param($td) Set-Prop (App $td).linuxParameters 'capabilities' ([pscustomobject]@{ add = @('SYS_PTRACE') }) }
  Refuse 'tmpfs' 'linuxParameters.tmpfs must not be set' { param($td) Set-Prop (App $td).linuxParameters 'tmpfs' @([pscustomobject]@{ containerPath = '/x'; size = 1 }) }

  # ---- negative: command
  foreach ($words in @(@('unknown'), @('migrate'), @('migrate', '--mode=auto'), @('migrate', '--mode=fresh', '--skip-verify=true'),
      @('migrate', '--mode=upgrade'), @('migrate --mode=fresh'), @('-Dx=y', 'help'), @('journal', 'verify', '--mode=fresh', '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562'))) {
    Refuse "command $($words -join '_')" 'command must be a known command' { param($td) Set-Command $td $words }.GetNewClosure()
  }
  Refuse 'no command' 'command must be a known command' { param($td) $null = (App $td).PSObject.Properties.Remove('command') }
  Refuse 'application command in the journal task' 'command must be a known command' { param($td) Set-Command $td @('migrate', '--mode=fresh') } 'Actual' 'Journal'
  Refuse 'template command' 'the template command must be help' { param($td) Set-Command $td @('migrate', '--mode=fresh') } 'Template'
  Refuse 'template example' 'a command example' { param($td) $td._commandExamples = @(, @('migrate', '--mode=auto')) } 'Template'

  # ---- negative: environment and secrets
  foreach ($name in @('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'LOADER_PATH', 'SPRING_PROFILES_ACTIVE', 'FLYWAY_LOCATIONS', 'FLYWAY_PASSWORD', 'ADMIN_INITIAL_PASSWORD', 'DB_PASSWORD', 'TZ')) {
    Refuse "environment $name" "environment $name is not used" { param($td) Remove-Secret $td $name; Set-Env $td $name 'x' }.GetNewClosure()
  }
  foreach ($name in @('DB_PASSWORD', 'MFA_ENCRYPTION_KEY', 'OIDC_CLIENT_SECRET', 'SPRING_DATASOURCE_PASSWORD')) {
    Refuse "secret $name" "secret $name must not be given" { param($td) Add-Secret $td $name }.GetNewClosure()
  }
  foreach ($name in @('ADMIN_INITIAL_PASSWORD', 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH', 'APP_DB_PASSWORD')) {
    Refuse "journal secret $name" "secret $name must not be given" { param($td) Add-Secret $td $name }.GetNewClosure() 'Actual' 'Journal'
  }
  Refuse 'both forms of the initial password' 'not both' { param($td) Add-Secret $td 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH' }
  Refuse 'fresh without the initial password' 'migrate --mode=fresh needs' { param($td) Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'; Set-Command $td @('migrate', '--mode=fresh') }
  Refuse 'app user without the password' '--app-user needs' { param($td) Set-Command $td @('verify', '--mode=fresh', '--app-user=ses_app') }
  Refuse 'secret ARN' 'must be the ARN' { param($td) @((App $td).secrets)[0].valueFrom = 'plain-value' }
  Refuse 'secret twice' 'appears twice' { param($td) Add-Secret $td 'FLYWAY_USER' }
  foreach ($name in @('EXPECTED_DB_HOST', 'EXPECTED_SCHEMA', 'FLYWAY_URL')) {
    Refuse "environment $name missing" "environment $name is required" { param($td) Remove-Env $td $name }.GetNewClosure()
  }
  foreach ($name in @('FLYWAY_USER', 'FLYWAY_PASSWORD')) {
    Refuse "secret $name missing" "secret $name is required" { param($td) Remove-Secret $td $name }.GetNewClosure()
  }
  Refuse 'image digest mismatch' 'must be the digest of the image' { param($td) Set-Env $td 'SES_MIGRATOR_IMAGE_DIGEST' ('sha256:' + ('b' * 64)) }

  # ---- negative: the connection
  $base = 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db'
  foreach ($case in @(@($base, 'FLYWAY_URL must be'), @("$base`?sslMode=REQUIRED", 'needs sslMode=VERIFY_IDENTITY'), @("$base`?serverTimezone=Asia/Tokyo", 'needs sslMode=VERIFY_IDENTITY'),
      @("$base`?sslMode=VERIFY_IDENTITY&autoReconnect=true", 'a parameter that the migrator refuses'), @("$base`?sslMode=VERIFY_IDENTITY&sslMode=DISABLED", 'has sslMode twice'),
      @("$base`?sslMode=VERIFY_IDENTITY#x", 'FLYWAY_URL must be'), @('jdbc:mysql://u@ses-db.abc.ap-northeast-1.rds.amazonaws.com/ses_manager_db?sslMode=VERIFY_IDENTITY', 'FLYWAY_URL must be'),
      @('jdbc:mysql://other.example/ses_manager_db?sslMode=VERIFY_IDENTITY', 'the host of FLYWAY_URL'),
      @('jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com/other?sslMode=VERIFY_IDENTITY', 'the schema of FLYWAY_URL'))) {
    $value = $case[0]
    Refuse "url $value" $case[1] { param($td) Set-Env $td 'FLYWAY_URL' $value }.GetNewClosure()
  }

  # ---- negative: storage and log
  Refuse 'EFS' 'volumes must be exactly tmp' { param($td) $td.volumes = @($td.volumes) + @([pscustomobject]@{ name = 'uploads'; efsVolumeConfiguration = [pscustomobject]@{ fileSystemId = 'fs-1' } }) }
  Refuse 'EFS as tmp' 'must not use efsVolumeConfiguration' { param($td) Set-Prop @($td.volumes)[0] 'efsVolumeConfiguration' ([pscustomobject]@{ fileSystemId = 'fs-1' }) }
  Refuse 'no tmp' 'volumes must be exactly tmp' { param($td) $td.volumes = @() }
  Refuse 'read-only tmp' 'mountPoints must be exactly' { param($td) @((App $td).mountPoints)[0].readOnly = $true }
  Refuse 'other mount path' 'mountPoints must be exactly' { param($td) @((App $td).mountPoints)[0].containerPath = '/app' }
  Refuse 'log driver' 'must use awslogs' { param($td) (App $td).logConfiguration.logDriver = 'splunk' }
  Refuse 'log group' 'needs awslogs-group' { param($td) $null = (App $td).logConfiguration.options.PSObject.Properties.Remove('awslogs-group') }
} finally {
  Remove-Item $Work -Recurse -Force -ErrorAction SilentlyContinue
}
if ($script:Failed.Count -gt 0) {
  $script:Failed | ForEach-Object { [Console]::Out.WriteLine("FAIL $_") }
  [Console]::Out.WriteLine("$($script:Failed.Count) of $($script:Count) cases failed")
  exit 1
}
[Console]::Out.WriteLine("migrator task definition self-test PASS ($($script:Count) cases)")
exit 0
