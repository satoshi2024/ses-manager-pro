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
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '../task-definition.migrator.json')).Path
$Self = (Get-Process -Id $PID).Path
$Utf8 = New-Object System.Text.UTF8Encoding $false
$Work = Join-Path ([System.IO.Path]::GetTempPath()) ('ses-migrator-td-selftest-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$script:Count = 0
$script:Failed = New-Object System.Collections.Generic.List[string]

$Templates = @{ 'Application' = 'migrator'; 'Journal' = 'migrator'; 'Admin' = 'migrator-admin'; 'JournalAdmin' = 'migrator-admin'; 'Ops' = 'migrator-ops' }
function Read-Template([string]$purpose = 'Application') {
  $path = Join-Path (Split-Path $TemplatePath) "task-definition.$($Templates[$purpose]).json"
  return ([System.IO.File]::ReadAllText($path) | ConvertFrom-Json)
}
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
  Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo'
  return $td
}
# The database that the person means (arguments of the command at run-task, never of the task definition).
$Expect = @('--expect-host=ses-db.abc.ap-northeast-1.rds.amazonaws.com', '--expect-schema=ses_manager_db')
$JournalExpect = @('--expect-host=ses-db.abc.ap-northeast-1.rds.amazonaws.com', '--expect-schema=privacy_journal', '--app-db-host=app-db.example',
  '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562')
$AppRole = 'arn:aws:iam::123456789012:role/ses-app-execution'
$MigratorRole = 'arn:aws:iam::123456789012:role/sesMigratorExecutionRole'
$AdminRole = 'arn:aws:iam::123456789012:role/sesMigratorAdminExecutionRole'
function Set-Secret($td, [string]$name, [string]$arn) { @((App $td).secrets | Where-Object { $_.name -ceq $name })[0].valueFrom = $arn }
$SecretArn = 'arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses/prod/db-AbCdEf:password'
$MasterArn = 'arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:rds!db-0f1e2d3c-4b5a-6978-AbCdEf:password::'
$AdminExpect = $Expect + @('--migrator-user=ses_migrator', '--client-cidr=10.0.0.0/16')
# The templates of Admin and Ops with real-looking values.
function New-Filled([string]$purpose) {
  $td = Read-Template $purpose
  foreach ($note in @('_usage', '_commandExamples')) { $null = $td.PSObject.Properties.Remove($note) }
  $td.executionRoleArn = ([string]$td.executionRoleArn).Replace('ACCOUNT_ID', '123456789012')
  if ($td.PSObject.Properties.Name -contains 'taskRoleArn') { $td.taskRoleArn = ([string]$td.taskRoleArn).Replace('ACCOUNT_ID', '123456789012') }
  $cd = App $td
  $cd.image = '123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-manager-migrator@sha256:' + ('a' * 64)
  foreach ($s in @($cd.secrets)) { $s.valueFrom = ([string]$s.valueFrom).Replace('ACCOUNT_ID', '123456789012').Replace('MASTER_SECRET_PLACEHOLDER', '0f1e2d3c-4b5a-6978') }
  Set-Env $td 'FLYWAY_URL' ([string]@($cd.environment)[0].value).Replace('DB_HOST_PLACEHOLDER', 'ses-db.abc.ap-northeast-1.rds.amazonaws.com')
  if ($purpose -eq 'Ops') {
    $efs = (Uploads $td).efsVolumeConfiguration
    $efs.fileSystemId = 'fs-0123456789abcdef0'
    $efs.authorizationConfig.accessPointId = 'fsap-0123456789abcdef0'
  }
  return $td
}
function Uploads($td) { @($td.volumes | Where-Object { $_.name -ceq 'uploads' })[0] }
function New-JournalAdmin { $td = New-Filled 'Admin'; Remove-Secret $td 'APP_DB_PASSWORD'; return $td }
# The username and the password of the secret of the app user of the hold record database (journal accounts --app-user).
$JournalAppArn = 'arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-journal-app-AbCdEf'
function Add-JournalApp($td) {
  $cd = App $td
  Set-Prop $cd 'secrets' (@($cd.secrets) + [pscustomobject]@{ name = 'APP_DB_USERNAME'; valueFrom = "${JournalAppArn}:username::" } +
    [pscustomobject]@{ name = 'APP_DB_PASSWORD'; valueFrom = "${JournalAppArn}:password::" })
}
function New-Journal {
  $td = New-Actual
  Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'
  Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/privacy_journal?sslMode=VERIFY_IDENTITY'
  return $td
}

function Invoke-Validator($td, [string]$mode, [string]$purpose, [string]$appRole = $AppRole, [string]$migratorRole = $MigratorRole, [string]$adminRole = $AdminRole) {
  $file = Join-Path $Work ("td-$($script:Count).json")
  [System.IO.File]::WriteAllText($file, ($td | ConvertTo-Json -Depth 32), $Utf8)
  $arguments = @('-NoProfile')
  if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
  $arguments += @('-File', $Validator, '-Mode', $mode, '-Purpose', $purpose, '-TaskDefinitionPath', $file)
  if ($mode -eq 'Actual' -and $appRole) { $arguments += @('-AppExecutionRoleArn', $appRole) }
  if ($mode -eq 'Actual' -and $migratorRole -and @('Admin', 'JournalAdmin', 'Ops') -ccontains $purpose) { $arguments += @('-MigratorExecutionRoleArn', $migratorRole) }
  if ($mode -eq 'Actual' -and $adminRole -and @('Admin', 'JournalAdmin') -cnotcontains $purpose) { $arguments += @('-AdminExecutionRoleArn', $adminRole) }
  $output = & $Self @arguments 2>&1 | Out-String
  return [pscustomobject]@{ Exit = $LASTEXITCODE; Output = $output }
}
function Pass([string]$name, $td, [string]$mode = 'Actual', [string]$purpose = 'Application') {
  if ($Filter -and $name -notlike "*$Filter*") { return }
  $script:Count++
  $r = Invoke-Validator $td $mode $purpose
  if ($r.Exit -ne 0) { $script:Failed.Add("$name`: expected PASS, exit $($r.Exit)`n$($r.Output)") }
}
# The change blocks are not closures: a closure runs in a dynamic module and does not see the functions of this script when the script
# itself does not run in the global scope (pwsh -Command ./this.ps1). A loop variable must not be named like a parameter of Refuse.
function Refuse([string]$name, [string]$message, [scriptblock]$change, [string]$mode = 'Actual', [string]$purpose = 'Application', [string]$appRole = $AppRole, [string]$migratorRole = $MigratorRole, [string]$adminRole = $AdminRole) {
  if ($Filter -and $name -notlike "*$Filter*") { return }
  $script:Count++
  $td = if ($mode -eq 'Template') { Read-Template $purpose } elseif ($purpose -eq 'Journal') { New-Journal } elseif ($purpose -eq 'JournalAdmin') { New-JournalAdmin
  } elseif ($purpose -eq 'Application') { New-Actual } else { New-Filled $purpose }
  & $change $td
  $r = Invoke-Validator $td $mode $purpose $appRole $migratorRole $adminRole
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
  foreach ($words in @(@('help'), (@('migrate', '--mode=fresh') + $Expect), (@('migrate') + $Expect + @('--from-version=74.3', '--mode=upgrade')),
      (@('verify', '--mode=upgrade') + $Expect), @('verify', '--mode=upgrade', '--expect-host=ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306', '--expect-schema=ses_manager_db'),
      (@('migrate', '--mode=fresh', '--app-user=ses_app') + $Expect), (@('journal', 'migrate', '--mode=fresh') + $JournalExpect))) {
    $td = Read-Template; $td._commandExamples = @(, $words); Pass "example $($words -join ' ')" $td 'Template'
  }
  $td = New-Actual; Add-Secret $td 'APP_DB_PASSWORD'; Pass 'password of the app user' $td
  $td = New-Actual; Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'; Pass 'without the initial password' $td
  $td = New-Actual; Remove-Secret $td 'ADMIN_INITIAL_PASSWORD'; Add-Secret $td 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH'; Pass 'initial password as a hash' $td
  $td = New-Actual; Set-Env $td 'SES_MIGRATOR_IMAGE_DIGEST' ('sha256:' + ('a' * 64)); Pass 'image digest' $td
  $td = [pscustomobject]@{ taskDefinition = (New-Actual) }; Pass 'describe-task-definition output' $td
  $td = New-Actual; Set-Prop (App $td) 'portMappings' @(); Set-Prop (App $td) 'privileged' $false; Set-Prop (App $td) 'entryPoint' @(); Pass 'empty values filled in by describe-task-definition' $td

  # ---- positive: the users of the database (Admin) and the uploads and the network (Ops)
  Pass 'admin template' (Read-Template 'Admin') 'Template' 'Admin'
  Pass 'admin actual' (New-Filled 'Admin') 'Actual' 'Admin'
  Pass 'journal admin actual' (New-JournalAdmin) 'Actual' 'JournalAdmin'
  Pass 'ops template' (Read-Template 'Ops') 'Template' 'Ops'
  Pass 'ops actual' (New-Filled 'Ops') 'Actual' 'Ops'
  foreach ($words in @((@('db', 'accounts', 'create', '--app-user=ses_app') + $AdminExpect), (@('db', 'accounts', 'check', '--app-user=ses_app') + $AdminExpect),
      (@('db', 'accounts', 'create', '--app-user=ses_app', '--rotate-password=migrator') + $AdminExpect),
      (@('journal', 'accounts', 'create') + $AdminExpect + @('--app-db-host=app-db.example', '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562')),
      (@('journal', 'accounts', 'create') + $AdminExpect + @('--app-db-host=app-db.example', '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562', '--app-user=ses_journal_appender')),
      (@('journal', 'accounts', 'check') + $AdminExpect + @('--app-db-host=app-db.example', '--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562', '--app-user=ses_journal_appender')))) {
    $td = Read-Template 'Admin'; $td._commandExamples = @(, $words); Pass "admin example $($words -join ' ')" $td 'Template' 'Admin'
  }
  foreach ($words in @(@('uploads', 'init', '--uploads-root=/app/uploads'), @('uploads', 'status', '--uploads-root=/app/uploads'),
      (@('uploads', 'verify', '--uploads-root=/app/uploads', '--names=show') + $Expect), @('net', 'preflight', '--clamd=clamd.internal:3310'),
      (@('net', 'preflight', '--smtp=smtp.example.com:465', '--smtp-tls=implicit', '--https=https://api.example.com/') + $Expect))) {
    $td = Read-Template 'Ops'; $td._commandExamples = @(, $words); Pass "ops example $($words -join ' ')" $td 'Template' 'Ops'
  }

  # ---- the version of a secret: AWSPENDING only for the passwords that Admin rotates (ops/migrator/README.md 8.4)
  foreach ($key in @('APP_DB_PASSWORD', 'MIGRATOR_DB_PASSWORD')) {
    $td = New-Filled 'Admin'; Set-Secret $td $key "${SecretArn}:AWSPENDING:"; Pass "admin: $key at AWSPENDING" $td 'Actual' 'Admin'
  }
  $td = New-JournalAdmin; Set-Secret $td 'MIGRATOR_DB_PASSWORD' "${SecretArn}:AWSPENDING:"; Pass 'journal admin: MIGRATOR_DB_PASSWORD at AWSPENDING' $td 'Actual' 'JournalAdmin'
  $td = New-Actual; Set-Secret $td 'FLYWAY_PASSWORD' "${SecretArn}:AWSCURRENT:"; Pass 'secret at AWSCURRENT' $td
  Refuse 'admin: secret of the master at AWSPENDING' 'must be read at its current version' { param($td) Set-Secret $td 'DB_MASTER_PASSWORD' $MasterArn.Replace('password::', 'password:AWSPENDING:') } 'Actual' 'Admin'
  Refuse 'admin: AWSPREVIOUS' 'must be read at its current version' { param($td) Set-Secret $td 'APP_DB_PASSWORD' "${SecretArn}:AWSPREVIOUS:" } 'Actual' 'Admin'
  Refuse 'admin: version id' 'must not be pinned to a version id' { param($td) Set-Secret $td 'APP_DB_PASSWORD' "${SecretArn}::0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0" } 'Actual' 'Admin'
  Refuse 'migrator: AWSPENDING' 'must be read at its current version' { param($td) Set-Secret $td 'FLYWAY_PASSWORD' "${SecretArn}:AWSPENDING:" }
  Refuse 'migrator: APP_DB_PASSWORD at AWSPENDING' 'must be read at its current version' { param($td) Add-Secret $td 'APP_DB_PASSWORD'; Set-Secret $td 'APP_DB_PASSWORD' "${SecretArn}:AWSPENDING:" }
  Refuse 'ops: AWSPENDING' 'must be read at its current version' { param($td) Set-Secret $td 'APP_DB_PASSWORD' "${SecretArn}:AWSPENDING:" } 'Actual' 'Ops'

  # ---- the secret of the master, by its value and by the role that may read it
  foreach ($key in @('FLYWAY_PASSWORD', 'FLYWAY_USER')) {
    Refuse "migrator: $key is the secret of the master" 'must not be the secret of the master' { param($td) Set-Secret $td $key $MasterArn }
    Refuse "journal migrator: $key is the secret of the master" 'must not be the secret of the master' { param($td) Set-Secret $td $key $MasterArn } 'Actual' 'Journal'
  }
  Refuse 'ops: the secret of the master' 'must not be the secret of the master' { param($td) Set-Secret $td 'APP_DB_PASSWORD' $MasterArn } 'Actual' 'Ops'
  Refuse 'admin: the secret of the master as another password' 'must not be the secret of the master' { param($td) Set-Secret $td 'APP_DB_PASSWORD' $MasterArn } 'Actual' 'Admin'
  Refuse 'admin: the master is another secret' 'must be the secret of the master that RDS manages' { param($td) Set-Secret $td 'DB_MASTER_PASSWORD' "${SecretArn}::" } 'Actual' 'Admin'
  Refuse 'migrator: execution role of Admin' 'must not be the execution role of the Admin task' { param($td) $td.executionRoleArn = $AdminRole }
  Refuse 'journal migrator: execution role of Admin' 'must not be the execution role of the Admin task' { param($td) $td.executionRoleArn = $AdminRole } 'Actual' 'Journal'
  Refuse 'ops: execution role of Admin' 'must not be the execution role of the Admin task' { param($td) $td.executionRoleArn = 'arn:aws:iam::210987654321:role/path/sesMigratorAdminExecutionRole' } 'Actual' 'Ops'
  Refuse 'migrator: Admin execution role not given' '-AdminExecutionRoleArn' { param($td) } 'Actual' 'Application' $AppRole $MigratorRole 'none'
  Refuse 'migrator template: execution role of Admin' 'must not be the execution role of the Admin task' { param($td) $td.executionRoleArn = 'arn:aws:iam::ACCOUNT_ID:role/sesMigratorAdminExecutionRole' } 'Template'

  # ---- negative: Admin. The secret of the master belongs to this task only.
  Refuse 'admin: own execution role (app)' 'must not be the execution role of the app' { param($td) $td.executionRoleArn = $AppRole } 'Actual' 'Admin'
  Refuse 'admin: own execution role (migrator)' 'must not be the execution role of the migrator' { param($td) $td.executionRoleArn = $MigratorRole } 'Actual' 'Admin'
  Refuse 'admin: migrator execution role not given' '-MigratorExecutionRoleArn' { param($td) } 'Actual' 'Admin' $AppRole 'none'
  Refuse 'admin: migrator role in the template' 'must not be the execution role of the migrator' { param($td) $td.executionRoleArn = 'arn:aws:iam::ACCOUNT_ID:role/sesMigratorExecutionRole' } 'Template' 'Admin'
  Refuse 'admin: task role' 'taskRoleArn must not be set' { param($td) Set-Prop $td 'taskRoleArn' 'arn:aws:iam::123456789012:role/x' } 'Actual' 'Admin'
  foreach ($key in @('DB_MASTER_USERNAME', 'DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD', 'APP_DB_PASSWORD')) {
    Refuse "admin: secret $key missing" "secret $key is required" { param($td) Remove-Secret $td $key } 'Actual' 'Admin'
  }
  foreach ($key in @('FLYWAY_USER', 'FLYWAY_PASSWORD', 'ADMIN_INITIAL_PASSWORD', 'APP_DB_USERNAME', 'MFA_ENCRYPTION_KEY')) {
    Refuse "admin: secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key } 'Actual' 'Admin'
  }
  foreach ($key in @('DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD')) {
    Refuse "admin: $key in environment" "environment $key is not used" { param($td) Remove-Secret $td $key; Set-Env $td $key 'x' } 'Actual' 'Admin'
  }
  foreach ($key in @('DB_MASTER_USERNAME', 'DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD', 'APP_DB_USERNAME')) {
    Refuse "migrator: secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key }
    Refuse "journal migrator: secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key } 'Actual' 'Journal'
  }
  # The app user of the hold record database: its username and password, both from the one secret that the app reads, at the current version.
  $td = New-JournalAdmin; Add-JournalApp $td; Pass 'journal admin: username and password of the app user of the hold record database' $td 'Actual' 'JournalAdmin'
  $td = New-JournalAdmin; Add-JournalApp $td; Set-Secret $td 'APP_DB_PASSWORD' "${JournalAppArn}:password:AWSCURRENT:"; Pass 'journal admin: app password at AWSCURRENT' $td 'Actual' 'JournalAdmin'
  Refuse 'journal admin: APP_DB_PASSWORD at AWSPENDING' 'must be read at its current version' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_PASSWORD' "${JournalAppArn}:password:AWSPENDING:" } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: APP_DB_USERNAME at AWSPENDING' 'must be read at its current version' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' "${JournalAppArn}:username:AWSPENDING:" } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app password without username' 'give both APP_DB_USERNAME and APP_DB_PASSWORD' { param($td) Add-JournalApp $td; Remove-Secret $td 'APP_DB_USERNAME' } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app username without password' 'give both APP_DB_USERNAME and APP_DB_PASSWORD' { param($td) Add-JournalApp $td; Remove-Secret $td 'APP_DB_PASSWORD' } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app username of another secret' 'keys username and password of one Secrets Manager secret' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' 'arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-db-AbCdEf:username::' } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app username in another account' 'keys username and password of one Secrets Manager secret' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' "$($JournalAppArn.Replace('123456789012', '210987654321')):username::" } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app keys swapped' 'keys username and password of one Secrets Manager secret' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' "${JournalAppArn}:password::"; Set-Secret $td 'APP_DB_PASSWORD' "${JournalAppArn}:username::" } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app username without a key' 'keys username and password of one Secrets Manager secret' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' $JournalAppArn } 'Actual' 'JournalAdmin'
  Refuse 'journal admin: app username in SSM' 'keys username and password of one Secrets Manager secret' { param($td) Add-JournalApp $td; Set-Secret $td 'APP_DB_USERNAME' 'arn:aws:ssm:ap-northeast-1:123456789012:parameter/ses/journal-app-user' } 'Actual' 'JournalAdmin'
  Refuse 'admin: EFS' 'volumes must be exactly tmp' { param($td) $td.volumes = @($td.volumes) + @([pscustomobject]@{ name = 'uploads'; efsVolumeConfiguration = [pscustomobject]@{ fileSystemId = 'fs-1' } }) } 'Actual' 'Admin'
  Refuse 'admin: TLS' 'needs sslMode=VERIFY_IDENTITY' { param($td) Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://ses-db.example:3306/x?sslMode=REQUIRED' } 'Actual' 'Admin'
  Refuse 'admin: command' 'command must be help' { param($td) Set-Command $td (@('db', 'accounts', 'create', '--app-user=ses_app') + $AdminExpect) } 'Actual' 'Admin'
  foreach ($words in @((@('db', 'accounts', 'create') + $AdminExpect), (@('db', 'accounts', 'create', '--app-user=ses_app') + $Expect), @('db', 'accounts'), (@('db', 'accounts', 'drop', '--app-user=ses_app') + $AdminExpect),
      (@('db', 'accounts', 'check', '--app-user=ses_app', '--rotate-password=app') + $AdminExpect), (@('db', 'accounts', 'create', '--app-user=ses_app', '--rotate-password=root') + $AdminExpect),
      (@('db', 'accounts', 'create', '--app-user=ses_app', '--migrator-user=ses_migrator', '--client-cidr=%') + $Expect),
      (@('db', 'accounts', 'create', '--app-user=ses_app', '--migrator-user=ses_migrator', '--client-cidr=10.0.0.0/8') + $Expect), (@('migrate', '--mode=fresh') + $Expect), @('uploads', 'init', '--uploads-root=/app/uploads'))) {
    Refuse "admin example $($words -join '_')" 'a command example' { param($td) $td._commandExamples = @(, $words) } 'Template' 'Admin'
  }
  Refuse 'migrator example of another task' 'a command example' { param($td) $td._commandExamples = @(, (@('db', 'accounts', 'check', '--app-user=ses_app') + $AdminExpect)) } 'Template'

  # ---- negative: Ops
  Refuse 'ops: no task role' 'taskRoleArn is required' { param($td) $null = $td.PSObject.Properties.Remove('taskRoleArn') } 'Actual' 'Ops'
  Refuse 'ops: task role is the execution role' 'taskRoleArn must not be the execution role' { param($td) $td.taskRoleArn = $td.executionRoleArn } 'Actual' 'Ops'
  Refuse 'ops: own execution role (migrator)' 'must not be the execution role of the migrator' { param($td) $td.executionRoleArn = $MigratorRole } 'Actual' 'Ops'
  foreach ($key in @('FLYWAY_USER', 'FLYWAY_PASSWORD', 'DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD', 'DB_PASSWORD')) {
    Refuse "ops: secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key } 'Actual' 'Ops'
  }
  foreach ($key in @('APP_DB_USERNAME', 'APP_DB_PASSWORD')) {
    Refuse "ops: secret $key missing" "secret $key is required" { param($td) Remove-Secret $td $key } 'Actual' 'Ops'
  }
  Refuse 'ops: no EFS' 'volumes must be exactly tmp and uploads' { param($td) $td.volumes = @($td.volumes | Where-Object { $_.name -ceq 'tmp' }) } 'Actual' 'Ops'
  Refuse 'ops: another volume' 'volumes must be exactly tmp and uploads' { param($td) $td.volumes = @($td.volumes) + @([pscustomobject]@{ name = 'x' }) } 'Actual' 'Ops'
  Refuse 'ops: uploads without EFS' 'must use efsVolumeConfiguration' { param($td) $null = (Uploads $td).PSObject.Properties.Remove('efsVolumeConfiguration') } 'Actual' 'Ops'
  Refuse 'ops: EFS without encryption' 'needs transitEncryption=ENABLED' { param($td) (Uploads $td).efsVolumeConfiguration.transitEncryption = 'DISABLED' } 'Actual' 'Ops'
  Refuse 'ops: EFS without IAM' 'needs authorizationConfig.iam=ENABLED' { param($td) (Uploads $td).efsVolumeConfiguration.authorizationConfig.iam = 'DISABLED' } 'Actual' 'Ops'
  Refuse 'ops: EFS root directory' 'must not set rootDirectory' { param($td) Set-Prop (Uploads $td).efsVolumeConfiguration 'rootDirectory' '/x' } 'Actual' 'Ops'
  Refuse 'ops: EFS without the access point' 'the access point of the uploads' { param($td) (Uploads $td).efsVolumeConfiguration.authorizationConfig.accessPointId = '' } 'Actual' 'Ops'
  Refuse 'ops: read-only uploads' 'uploads on /app/uploads, writable' { param($td) @((App $td).mountPoints | Where-Object { $_.sourceVolume -ceq 'uploads' })[0].readOnly = $true } 'Actual' 'Ops'
  Refuse 'ops: uploads on another path' 'uploads on /app/uploads, writable' { param($td) @((App $td).mountPoints | Where-Object { $_.sourceVolume -ceq 'uploads' })[0].containerPath = '/app' } 'Actual' 'Ops'
  foreach ($words in @(@('uploads', 'init'), @('uploads', 'stage', '--uploads-root=/app/uploads'), @('uploads', 'verify', '--uploads-root=/app/uploads'), @('net', 'preflight'),
      (@('uploads', 'verify', '--uploads-root=/app/uploads', '--names=all') + $Expect), @('net', 'preflight', '--oidc-issuer=http://idp.example.com'), (@('db', 'accounts', 'check', '--app-user=ses_app') + $AdminExpect))) {
    Refuse "ops example $($words -join '_')" 'a command example' { param($td) $td._commandExamples = @(, $words) } 'Template' 'Ops'
  }

  # ---- negative: the task
  Refuse 'placeholder' 'a placeholder remains' { param($td) Set-Env $td 'FLYWAY_URL' 'jdbc:mysql://DB_HOST_PLACEHOLDER:3306/x?sslMode=VERIFY_IDENTITY' }
  Refuse 'notes' 'remove the note fields' { param($td) Set-Prop $td '_usage' 'x' }
  Refuse 'network mode' 'networkMode must be awsvpc' { param($td) $td.networkMode = 'bridge' }
  Refuse 'compatibility' 'must contain FARGATE' { param($td) $td.requiresCompatibilities = @('EC2') }
  Refuse 'platform' 'runtimePlatform must be' { param($td) $td.runtimePlatform.cpuArchitecture = 'ARM64' }
  Refuse 'task cpu' 'task cpu must be' { param($td) $td.cpu = '256' }
  Refuse 'task cpu and memory' 'task cpu 2048 needs' { param($td) $td.cpu = '2048' }
  Refuse 'task role' 'taskRoleArn must not be set' { param($td) Set-Prop $td 'taskRoleArn' 'arn:aws:iam::123456789012:role/x' }
  Refuse 'execution role missing' 'executionRoleArn is required' { param($td) $null = $td.PSObject.Properties.Remove('executionRoleArn') }
  Refuse 'execution role of the app' 'must not be the execution role of the app' { param($td) $td.executionRoleArn = $AppRole }
  Refuse 'execution role of the app, other account or path' 'must not be the execution role of the app' { param($td) $td.executionRoleArn = 'arn:aws:iam::210987654321:role/path/ses-app-execution' }
  Refuse 'app execution role not given' '-AppExecutionRoleArn' { param($td) } 'Actual' 'Application' 'none'
  Refuse 'app execution role in the template' 'must not be the execution role of the app' { param($td) $td.executionRoleArn = 'arn:aws:iam::ACCOUNT_ID:role/ecsTaskExecutionRole' } 'Template'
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

  # ---- negative: command (help only, in the definition) and the examples of the template
  foreach ($words in @((@('migrate', '--mode=fresh') + $Expect), (@('verify', '--mode=upgrade') + $Expect), @('unknown'), @('help', 'extra'), @('help ', ''), @('-Dx=y', 'help'))) {
    Refuse "command $($words -join '_')" 'command must be help' { param($td) Set-Command $td $words }
  }
  Refuse 'no command' 'command must be help' { param($td) $null = (App $td).PSObject.Properties.Remove('command') }
  Refuse 'journal command' 'command must be help' { param($td) Set-Command $td (@('journal', 'verify', '--mode=upgrade') + $JournalExpect) } 'Actual' 'Journal'
  Refuse 'template command' 'command must be help' { param($td) Set-Command $td (@('migrate', '--mode=fresh') + $Expect) } 'Template'
  foreach ($words in @(@('unknown'), @('migrate'), @('migrate', '--mode=fresh'), (@('migrate', '--mode=auto') + $Expect), (@('migrate', '--mode=fresh', '--skip-verify=true') + $Expect),
      (@('migrate', '--mode=upgrade') + $Expect), (@('migrate', '--mode=fresh', '--from-version=203') + $Expect), @('migrate --mode=fresh'), @('-Dx=y', 'help'),
      (@('migrate', '--mode=fresh') + $Expect + @('--mode=fresh')), (@('migrate', '--mode=fresh') + $Expect + @('extra')), @('migrate', '--mode=fresh', '--expect-schema=ses_manager_db'),
      (@('journal', 'migrate', '--mode=fresh') + @($JournalExpect | Where-Object { $_ -notlike '--app-db-host=*' })))) {
    Refuse "example $($words -join '_')" 'a command example' { param($td) $td._commandExamples = @(, $words) } 'Template'
  }
  Refuse 'no example' 'the template needs _commandExamples' { param($td) $td._commandExamples = @() } 'Template'

  # ---- negative: environment and secrets
  foreach ($key in @('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'LOADER_PATH', 'SPRING_PROFILES_ACTIVE', 'FLYWAY_LOCATIONS', 'FLYWAY_PASSWORD', 'ADMIN_INITIAL_PASSWORD', 'DB_PASSWORD', 'TZ', 'EXPECTED_DB_HOST', 'EXPECTED_SCHEMA')) {
    Refuse "environment $key" "environment $key is not used" { param($td) Remove-Secret $td $key; Set-Env $td $key 'x' }
  }
  foreach ($key in @('DB_PASSWORD', 'MFA_ENCRYPTION_KEY', 'OIDC_CLIENT_SECRET', 'SPRING_DATASOURCE_PASSWORD')) {
    Refuse "secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key }
  }
  foreach ($key in @('ADMIN_INITIAL_PASSWORD', 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH', 'APP_DB_PASSWORD')) {
    Refuse "journal secret $key" "secret $key must not be given" { param($td) Add-Secret $td $key } 'Actual' 'Journal'
  }
  Refuse 'both forms of the initial password' 'not both' { param($td) Add-Secret $td 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH' }
  Refuse 'secret ARN' 'must be the ARN' { param($td) @((App $td).secrets)[0].valueFrom = 'plain-value' }
  Refuse 'secret twice' 'appears twice' { param($td) Add-Secret $td 'FLYWAY_USER' }
  Refuse 'environment FLYWAY_URL missing' 'environment FLYWAY_URL is required' { param($td) Remove-Env $td 'FLYWAY_URL' }
  foreach ($key in @('FLYWAY_USER', 'FLYWAY_PASSWORD')) {
    Refuse "secret $key missing" "secret $key is required" { param($td) Remove-Secret $td $key }
  }
  Refuse 'image digest mismatch' 'must be the digest of the image' { param($td) Set-Env $td 'SES_MIGRATOR_IMAGE_DIGEST' ('sha256:' + ('b' * 64)) }

  # ---- negative: the connection
  $base = 'jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db'
  foreach ($case in @(@($base, 'FLYWAY_URL must be'), @("$base`?sslMode=REQUIRED", 'needs sslMode=VERIFY_IDENTITY'), @("$base`?serverTimezone=Asia/Tokyo", 'needs sslMode=VERIFY_IDENTITY'),
      @("$base`?sslMode=VERIFY_IDENTITY&autoReconnect=true", 'a parameter that the migrator refuses'), @("$base`?sslMode=VERIFY_IDENTITY&sslMode=DISABLED", 'has sslMode twice'),
      @("$base`?sslMode=VERIFY_IDENTITY#x", 'FLYWAY_URL must be'), @("$base`?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/a+b", 'FLYWAY_URL must be'), @('jdbc:mysql://u@ses-db.abc.ap-northeast-1.rds.amazonaws.com/ses_manager_db?sslMode=VERIFY_IDENTITY', 'FLYWAY_URL must be'))) {
    $value = $case[0]
    Refuse "url $value" $case[1] { param($td) Set-Env $td 'FLYWAY_URL' $value }
  }

  # ---- negative: storage and log
  Refuse 'EFS' 'volumes must be exactly tmp' { param($td) $td.volumes = @($td.volumes) + @([pscustomobject]@{ name = 'uploads'; efsVolumeConfiguration = [pscustomobject]@{ fileSystemId = 'fs-1' } }) }
  Refuse 'EFS as tmp' 'must not use efsVolumeConfiguration' { param($td) Set-Prop @($td.volumes)[0] 'efsVolumeConfiguration' ([pscustomobject]@{ fileSystemId = 'fs-1' }) }
  Refuse 'no tmp' 'volumes must be exactly tmp' { param($td) $td.volumes = @() }
  Refuse 'read-only tmp' 'mountPoints must be exactly' { param($td) @((App $td).mountPoints)[0].readOnly = $true }
  Refuse 'other mount path' 'mountPoints must be exactly' { param($td) @((App $td).mountPoints)[0].containerPath = '/app' }
  Refuse 'log mode' 'needs mode=non-blocking' { param($td) (App $td).logConfiguration.options.mode = 'blocking' }
  Refuse 'log mode not given' 'needs mode=non-blocking' { param($td) $null = (App $td).logConfiguration.options.PSObject.Properties.Remove('mode') }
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
