#Requires -Version 5.1
# Static validation of the ECS task definition of the migrator image (one-off task) - no AWS API calls.
#
#   -Mode Template (default): checks the repository template of the purpose, whose values are placeholders (task-definition.migrator.json,
#     task-definition.migrator-admin.json for Admin and JournalAdmin, task-definition.migrator-ops.json for Ops).
#   -Mode Actual: checks a definition with real values (the JSON you register, or the output of
#     `aws ecs describe-task-definition`). No placeholder may remain and the image must be pinned by a registry digest.
#   -Purpose Application (default): the task of the business database. -Purpose Journal: the task of the hold record database; it
#     must not carry the initial password of the administrator nor the password of the app user.
#   -Purpose Admin: the task that creates the schema and the users of the business database as the RDS master (db accounts).
#     -Purpose JournalAdmin: the same for the hold record database. Only these two may carry the secret of the master.
#     JournalAdmin may also carry APP_DB_USERNAME and APP_DB_PASSWORD, both or neither, from one secret: the username and the
#     password of the app user of the hold record database, which it creates with table privileges only (journal accounts create
#     --app-user, after journal migrate --mode=fresh created the tables). The migrator refuses an --app-user other than that username.
#   -Purpose Ops: the task of the uploads and network checks (uploads, net preflight). Only this one mounts the EFS of the app and has
#     a task role (for the IAM authorization of EFS).
#   -AppExecutionRoleArn <arn>: the execution role of the app task (required with -Mode Actual). The migrator must use another one,
#     because the execution role reads the secrets: the app must not be able to read the password of the migrator.
#   -MigratorExecutionRoleArn <arn>: the execution role of the migrator (required with -Mode Actual for Admin, JournalAdmin and Ops).
#     They must use another one: the role of the migrator must not be able to read the secret of the master.
#   -AdminExecutionRoleArn <arn>: the execution role of the Admin task (required with -Mode Actual for Application, Journal and Ops), for
#     the same reason. The value of a secret that RDS manages (secret:rds!...) is accepted only as the master of Admin and JournalAdmin.
#     A secret is read at its current version; the version stage AWSPENDING is accepted only for the passwords that Admin rotates
#     (Admin: MIGRATOR_DB_PASSWORD and APP_DB_PASSWORD; JournalAdmin: MIGRATOR_DB_PASSWORD only, because the app reads the current
#     version of its password, and a new app user created with the pending one could not connect).
#
# The task definition of the app is checked by validate-task-definition.ps1, which refuses command and entryPoint: only this
# definition may set command, and only to help. The real command carries the database that the person means (--expect-host and
# --expect-schema) and is given at run-task: in the definition, both would be wrong together when a definition is copied. A failure
# names settings and states what was expected; it never prints the value of a setting. Exit code 0 = pass, 1 = fail.
param(
  [ValidateSet('Template', 'Actual')][string]$Mode = 'Template',
  [ValidateSet('Application', 'Journal', 'Admin', 'JournalAdmin', 'Ops')][string]$Purpose = 'Application',
  [string]$TaskDefinitionPath = '',
  [string]$AppExecutionRoleArn = '',
  [string]$MigratorExecutionRoleArn = '',
  [string]$AdminExecutionRoleArn = ''
)

$ErrorActionPreference = 'Stop'
$Templates = @{ 'Application' = 'migrator'; 'Journal' = 'migrator'; 'Admin' = 'migrator-admin'; 'JournalAdmin' = 'migrator-admin'; 'Ops' = 'migrator-ops' }
# The purposes of the command examples that a template may show.
$TemplatePurposes = @{ 'migrator' = @('Application', 'Journal'); 'migrator-admin' = @('Admin', 'JournalAdmin'); 'migrator-ops' = @('Ops') }
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot "../task-definition.$($Templates[$Purpose]).json")).Path
$OwnMigratorRole = ($Purpose -eq 'Application' -or $Purpose -eq 'Journal')
$TdPath = if ($TaskDefinitionPath) { (Resolve-Path $TaskDefinitionPath).Path } else { $TemplatePath }
$Container = 'ses-migrator'

function Fail([string]$message) {
  [Console]::Out.WriteLine("FAIL $message")
  exit 1
}
function Ok([string]$message) { [Console]::Out.WriteLine("PASS $message") }
# describe-task-definition fills in false, empty strings and empty lists.
function Test-Given([object]$value) {
  if ($null -eq $value) { return $false }
  if ($value -is [bool]) { return $value }
  if ($value -is [string]) { return ($value -ne '') }
  if ($value -is [System.Collections.ICollection]) { return ($value.Count -gt 0) }
  return $true
}

$raw = [System.IO.File]::ReadAllText($TdPath)
$doc = $raw | ConvertFrom-Json
$td = if ($doc.PSObject.Properties.Name -contains 'taskDefinition') { $doc.taskDefinition } else { $doc }

# ---- the task
if ($Mode -eq 'Actual') {
  $notes = @($td.PSObject.Properties.Name | Where-Object { $_.StartsWith('_') })
  if ($notes.Count -gt 0) { Fail "remove the note fields before registering: $($notes -join ',')" }
  if ($raw -cmatch '_PLACEHOLDER(?![A-Z_])|ACCOUNT_ID|@sha256:IMAGE_DIGEST') { Fail 'a placeholder remains' }
}
if ([string]$td.networkMode -cne 'awsvpc') { Fail 'networkMode must be awsvpc' }
if (@($td.requiresCompatibilities) -cnotcontains 'FARGATE') { Fail 'requiresCompatibilities must contain FARGATE' }
if ([string]$td.runtimePlatform.cpuArchitecture -cne 'X86_64' -or [string]$td.runtimePlatform.operatingSystemFamily -cne 'LINUX') {
  Fail 'runtimePlatform must be LINUX on X86_64: the image is built for linux/amd64 only'
}
if ([string]$td.cpu -notmatch '^(512|1024|2048)\z' -or [string]$td.memory -notmatch '^(2048|3072|4096|5120|6144|7168|8192)\z') {
  Fail 'task cpu must be 512, 1024 or 2048 and memory 2048 to 8192 (MiB)'
}
if ([int]$td.cpu -eq 512 -and [int]$td.memory -gt 4096) { Fail 'task cpu 512 allows memory up to 4096' }
if ([int]$td.cpu -eq 2048 -and [int]$td.memory -lt 4096) { Fail 'task cpu 2048 needs memory from 4096' }
if ($Purpose -eq 'Ops') {
  if (-not (Test-Given $td.taskRoleArn)) { Fail 'taskRoleArn is required: the EFS is mounted with the IAM authorization of the task role' }
  if ([string]$td.taskRoleArn -eq [string]$td.executionRoleArn) { Fail 'taskRoleArn must not be the execution role' }
} elseif (Test-Given $td.taskRoleArn) { Fail 'taskRoleArn must not be set: the migrator calls no AWS API' }
if (-not (Test-Given $td.executionRoleArn)) { Fail 'executionRoleArn is required (it reads the secrets of the migrator)' }
if ($Mode -eq 'Actual') {
  if ($AppExecutionRoleArn -notmatch '\Aarn:aws[a-z-]*:iam::[0-9]{12}:role/\S+\z') { Fail '-AppExecutionRoleArn <arn of the execution role of the app> is required with -Mode Actual' }
  if ([string]$td.executionRoleArn -eq $AppExecutionRoleArn) { Fail 'executionRoleArn must not be the execution role of the app: the app role must not read the secrets of the migrator' }
  $appRoleName = ($AppExecutionRoleArn -split '/')[-1]
} else {
  $appTemplate = [System.IO.File]::ReadAllText((Resolve-Path (Join-Path $PSScriptRoot '../task-definition.prod.json')).Path) | ConvertFrom-Json
  $appRoleName = ([string]$appTemplate.executionRoleArn -split '/')[-1]
}
if (([string]$td.executionRoleArn -split '/')[-1] -ceq $appRoleName) { Fail 'executionRoleArn must not be the execution role of the app: the app role must not read the secrets of the migrator' }
if (-not $OwnMigratorRole) {
  if ($Mode -eq 'Actual') {
    if ($MigratorExecutionRoleArn -notmatch '\Aarn:aws[a-z-]*:iam::[0-9]{12}:role/\S+\z') { Fail '-MigratorExecutionRoleArn <arn of the execution role of the migrator> is required with -Mode Actual for this purpose' }
    $migratorRoleName = ($MigratorExecutionRoleArn -split '/')[-1]
  } else {
    $migratorTemplate = [System.IO.File]::ReadAllText((Resolve-Path (Join-Path $PSScriptRoot '../task-definition.migrator.json')).Path) | ConvertFrom-Json
    $migratorRoleName = ([string]$migratorTemplate.executionRoleArn -split '/')[-1]
  }
  if (([string]$td.executionRoleArn -split '/')[-1] -ceq $migratorRoleName) { Fail 'executionRoleArn must not be the execution role of the migrator: each role reads only the secrets of its own task' }
}
if ($Purpose -ne 'Admin' -and $Purpose -ne 'JournalAdmin') {
  if ($Mode -eq 'Actual') {
    if ($AdminExecutionRoleArn -notmatch '\Aarn:aws[a-z-]*:iam::[0-9]{12}:role/\S+\z') { Fail '-AdminExecutionRoleArn <arn of the execution role of the Admin task> is required with -Mode Actual for this purpose' }
    $adminRoleName = ($AdminExecutionRoleArn -split '/')[-1]
  } else {
    $adminTemplate = [System.IO.File]::ReadAllText((Resolve-Path (Join-Path $PSScriptRoot '../task-definition.migrator-admin.json')).Path) | ConvertFrom-Json
    $adminRoleName = ([string]$adminTemplate.executionRoleArn -split '/')[-1]
  }
  if (([string]$td.executionRoleArn -split '/')[-1] -ceq $adminRoleName) { Fail 'executionRoleArn must not be the execution role of the Admin task: only that role may read the secret of the master' }
}
foreach ($field in @('ipcMode', 'pidMode', 'placementConstraints', 'proxyConfiguration', 'inferenceAccelerators')) {
  if (Test-Given $td.$field) { Fail "task $field must not be set" }
}
Ok 'task: Fargate, LINUX X86_64, no task role, own execution role'

# ---- exactly one container
$names = @($td.containerDefinitions | ForEach-Object { [string]$_.name })
if ($names.Count -ne 1 -or $names[0] -cne $Container) { Fail "the task must hold exactly one container, $Container" }
$c = @($td.containerDefinitions)[0]
if ($Mode -eq 'Template') {
  if ([string]$c.image -cnotmatch '@sha256:IMAGE_DIGEST\z') { Fail 'the template image must end with @sha256:IMAGE_DIGEST' }
} elseif ([string]$c.image -cnotmatch '\A[0-9]{12}\.dkr\.ecr\.[a-z0-9-]+\.amazonaws\.com/[a-z0-9._/-]+@sha256:[0-9a-f]{64}\z') {
  Fail 'image must be an ECR image pinned by @sha256:<64 hex> (no tag)'
}
if ($c.essential -ne $true) { Fail 'essential must be true' }
if ($c.readonlyRootFilesystem -ne $true) { Fail 'readonlyRootFilesystem must be true' }
if ($c.linuxParameters.initProcessEnabled -ne $true) { Fail 'linuxParameters.initProcessEnabled must be true' }
if (-not ($c.stopTimeout -is [int] -or $c.stopTimeout -is [long]) -or $c.stopTimeout -ne 120) { Fail 'stopTimeout must be 120, the maximum: a stopped task still has to finish the statement in progress' }
foreach ($size in @(@('cpu', 256), @('memory', 1024))) {
  $value = $c.($size[0])
  if (-not ($value -is [int] -or $value -is [long]) -or $value -lt $size[1]) { Fail "container $($size[0]) must be a whole number of at least $($size[1])" }
}
foreach ($field in @('entryPoint', 'environmentFiles', 'portMappings', 'healthCheck', 'dependsOn', 'volumesFrom', 'user', 'privileged', 'workingDirectory',
    'disableNetworking', 'dnsServers', 'dnsSearchDomains', 'extraHosts', 'links', 'hostname', 'ulimits', 'systemControls', 'resourceRequirements',
    'firelensConfiguration', 'repositoryCredentials', 'restartPolicy', 'dockerSecurityOptions', 'interactive', 'pseudoTerminal', 'credentialSpecs')) {
  if (Test-Given $c.$field) { Fail "container $field must not be set" }
}
foreach ($field in @('tmpfs', 'devices', 'sharedMemorySize', 'maxSwap', 'swappiness')) {
  if (Test-Given $c.linuxParameters.$field) { Fail "container linuxParameters.$field must not be set" }
}
if (@($c.linuxParameters.capabilities.add | Where-Object { $_ }).Count -gt 0) { Fail 'container linuxParameters.capabilities.add must not be set' }
Ok 'container: image user, read-only root, init process, stopTimeout 120, no port, no health check, no entryPoint'

# ---- command: help only. The examples of the template are checked with the words and options of the migrator.
$hostPattern = '[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?'
$optionPatterns = @{
  'mode' = '(fresh|upgrade)'; 'from-version' = '[0-9]{1,9}(\.[0-9]{1,9}){0,3}'; 'expect-host' = $hostPattern; 'expect-schema' = '[A-Za-z0-9_]{1,64}'
  'app-user' = '[A-Za-z0-9_.-]{1,32}'; 'app-db-host' = $hostPattern; 'app-server-uuid' = '[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}'
  'migrator-user' = '[A-Za-z][A-Za-z0-9_]{0,31}'; 'client-cidr' = '[0-9]{1,3}(\.[0-9]{1,3}){3}/(1[6-9]|2[0-9]|3[0-2])'
  'rotate-password' = '(migrator|app)'; 'discard-old-password' = '(migrator|app)'; 'uploads-root' = '/[A-Za-z0-9._/-]+'; 'names' = 'show'
  'oidc-issuer' = 'https://[A-Za-z0-9._~:/-]+'; 'https' = 'https://[A-Za-z0-9._~:/-]+'; 'smtp' = '[A-Za-z0-9.-]+:[0-9]{1,5}'
  'smtp-tls' = '(starttls|implicit)'; 'clamd' = '[A-Za-z0-9.-]+:[0-9]{1,5}'
}
# The commands: purpose, options that must be given, options that may be given.
$target = @('expect-host', 'expect-schema')
$journal = @('app-db-host', 'app-server-uuid')
$passwords = @('rotate-password', 'discard-old-password')
$commands = @{
  'migrate' = @('Application', ($target + @('mode')), @('from-version', 'app-user')); 'verify' = @('Application', ($target + @('mode')), @('app-user'))
  'journal migrate' = @('Journal', ($target + $journal + @('mode')), @('from-version')); 'journal verify' = @('Journal', ($target + $journal + @('mode')), @())
  'db accounts create' = @('Admin', ($target + @('migrator-user', 'app-user', 'client-cidr')), $passwords)
  'db accounts check' = @('Admin', ($target + @('migrator-user', 'app-user', 'client-cidr')), @())
  'journal accounts create' = @('JournalAdmin', ($target + $journal + @('migrator-user', 'client-cidr')), ($passwords + @('app-user')))
  'journal accounts check' = @('JournalAdmin', ($target + $journal + @('migrator-user', 'client-cidr')), @('app-user'))
  'uploads init' = @('Ops', @('uploads-root'), @()); 'uploads status' = @('Ops', @('uploads-root'), @())
  'uploads verify' = @('Ops', ($target + @('uploads-root')), @('names'))
  'net preflight' = @('Ops', @(), ($target + @('oidc-issuer', 'smtp', 'smtp-tls', 'clamd', 'https', 'uploads-root')))
}
# The options of a command, or $null when the words are not a command of the migrator (options in any order, each at most once).
function Read-Command([object[]]$words, [string[]]$purposes) {
  if ($words.Count -eq 1 -and [string]$words[0] -ceq 'help') { return @{ 'command' = 'help' } }
  $names = @($words | Where-Object { -not ([string]$_).StartsWith('-') }) -join ' '
  if (-not $commands.ContainsKey($names) -or $purposes -cnotcontains $commands[$names][0]) { return $null }
  $mustGive = @($commands[$names][1])
  $mayGive = @($commands[$names][2])
  $result = @{ 'command' = $names }
  $seenOption = $false
  foreach ($word in $words) {
    $match = [regex]::Match([string]$word, '\A--([a-z-]+)=(\S+)\z')
    if (-not $match.Success) {
      if ($seenOption -or ([string]$word -cnotmatch '\A[a-z]+\z')) { return $null }
      continue
    }
    $seenOption = $true
    $name = $match.Groups[1].Value
    if (($mustGive + $mayGive) -cnotcontains $name -or $result.ContainsKey($name) -or $match.Groups[2].Value -cnotmatch "\A$($optionPatterns[$name])\z") { return $null }
    $result[$name] = $match.Groups[2].Value
  }
  foreach ($name in $mustGive) {
    if (-not $result.ContainsKey($name)) { return $null }
  }
  if ($mayGive -ccontains 'from-version' -and (($result['mode'] -ceq 'upgrade') -ne $result.ContainsKey('from-version'))) { return $null }
  if ($names -ceq 'net preflight' -and $result.Count -lt 2) { return $null }
  return $result
}
$command = @($c.command | Where-Object { $null -ne $_ })
if ($command.Count -ne 1 -or [string]$command[0] -cne 'help') { Fail 'command must be help: the real command, with the database that the person means, is given at run-task' }
Ok 'command: help'

# ---- environment and secrets: only the names of the migrator
$environment = @{}
foreach ($entry in @($c.environment | Where-Object { $_ })) {
  if ($environment.ContainsKey([string]$entry.name)) { Fail "environment $($entry.name) appears twice" }
  $environment[[string]$entry.name] = [string]$entry.value
}
$secrets = @{}
foreach ($entry in @($c.secrets | Where-Object { $_ })) {
  if ($secrets.ContainsKey([string]$entry.name) -or $environment.ContainsKey([string]$entry.name)) { Fail "secret $($entry.name) appears twice" }
  $secrets[[string]$entry.name] = [string]$entry.valueFrom
}
foreach ($name in $environment.Keys) {
  if (@('FLYWAY_URL', 'SES_MIGRATOR_IMAGE_DIGEST') -cnotcontains $name) {
    Fail "environment $name is not used by the migrator (secrets belong to secrets; JVM, Spring and other Flyway settings are refused by the migrator)"
  }
}
$requiredSecrets = switch ($Purpose) {
  'Admin' { @('DB_MASTER_USERNAME', 'DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD', 'APP_DB_PASSWORD') }
  'JournalAdmin' { @('DB_MASTER_USERNAME', 'DB_MASTER_PASSWORD', 'MIGRATOR_DB_PASSWORD') }
  'Ops' { @('APP_DB_USERNAME', 'APP_DB_PASSWORD') }
  default { @('FLYWAY_USER', 'FLYWAY_PASSWORD') }
}
$allowedSecrets = @($requiredSecrets)
if ($Purpose -eq 'Application') { $allowedSecrets += @('ADMIN_INITIAL_PASSWORD', 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH', 'APP_DB_PASSWORD') }
if ($Purpose -eq 'JournalAdmin') { $allowedSecrets += @('APP_DB_USERNAME', 'APP_DB_PASSWORD') }
foreach ($name in $secrets.Keys) {
  if ($allowedSecrets -cnotcontains $name) { Fail "secret $name must not be given to this task" }
  $arn = $secrets[$name]
  if ($Mode -eq 'Actual' -and $arn -cnotmatch '\Aarn:aws:(secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:|ssm:[a-z0-9-]+:[0-9]{12}:parameter/)\S+\z') {
    Fail "secret $name must be the ARN of a Secrets Manager secret or an SSM parameter"
  }
  # arn:aws:secretsmanager:<region>:<account>:secret:<name>[:<json key>[:<version stage>[:<version id>]]]
  $master = ($name -ceq 'DB_MASTER_USERNAME' -or $name -ceq 'DB_MASTER_PASSWORD')
  if ($arn.Contains(':secret:rds!') -ne $master) {
    if ($master) { Fail "secret $name must be the secret of the master that RDS manages (secret:rds!...)" }
    Fail "secret $name must not be the secret of the master: only the Admin task may read it"
  }
  if ($arn -cmatch '\Aarn:aws:secretsmanager:') {
    $parts = @($arn -split ':')
    $stage = if ($parts.Count -gt 8) { $parts[8] } else { '' }
    $version = if ($parts.Count -gt 9) { $parts[9] } else { '' }
    if ($parts.Count -gt 10 -or $version -ne '') { Fail "secret $name must not be pinned to a version id" }
    $rotated = (($Purpose -eq 'Admin' -and ($name -ceq 'APP_DB_PASSWORD' -or $name -ceq 'MIGRATOR_DB_PASSWORD')) -or
      ($Purpose -eq 'JournalAdmin' -and $name -ceq 'MIGRATOR_DB_PASSWORD'))
    if ($stage -cne '' -and $stage -cne 'AWSCURRENT' -and -not ($rotated -and $stage -cne '' -and $stage -ceq 'AWSPENDING')) {
      Fail "secret $name must be read at its current version (AWSPENDING is for the passwords that the Admin task rotates)"
    }
  }
}
if (-not $environment.ContainsKey('FLYWAY_URL') -or $environment['FLYWAY_URL'] -eq '') { Fail 'environment FLYWAY_URL is required' }
foreach ($name in $requiredSecrets) {
  if (-not $secrets.ContainsKey($name)) { Fail "secret $name is required" }
}
if ($Purpose -eq 'JournalAdmin' -and ($secrets.ContainsKey('APP_DB_USERNAME') -or $secrets.ContainsKey('APP_DB_PASSWORD'))) {
  # The app user of the hold record database: the username is compared with --app-user, the password is set by create. Both must be
  # the keys of the one secret that the app reads, or the user would be created under another name or with another password.
  if (-not ($secrets.ContainsKey('APP_DB_USERNAME') -and $secrets.ContainsKey('APP_DB_PASSWORD'))) {
    Fail 'give both APP_DB_USERNAME and APP_DB_PASSWORD (the username and the password of the secret of the app user of the hold record database), or neither'
  }
  $appUser = @($secrets['APP_DB_USERNAME'] -split ':')
  $appPassword = @($secrets['APP_DB_PASSWORD'] -split ':')
  if ($secrets['APP_DB_USERNAME'] -cnotmatch '\Aarn:aws:secretsmanager:' -or $secrets['APP_DB_PASSWORD'] -cnotmatch '\Aarn:aws:secretsmanager:' -or
      $appUser.Count -lt 8 -or $appPassword.Count -lt 8 -or (($appUser[0..6]) -join ':') -cne (($appPassword[0..6]) -join ':') -or
      $appUser[7] -cne 'username' -or $appPassword[7] -cne 'password') {
    Fail 'APP_DB_USERNAME and APP_DB_PASSWORD must be the keys username and password of one Secrets Manager secret (the secret of the app user of the hold record database)'
  }
}
if ($secrets.ContainsKey('ADMIN_INITIAL_PASSWORD') -and $secrets.ContainsKey('FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH')) {
  Fail 'give either ADMIN_INITIAL_PASSWORD or FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH, not both'
}
if ($environment.ContainsKey('SES_MIGRATOR_IMAGE_DIGEST') -and $Mode -eq 'Actual' -and -not ([string]$c.image).EndsWith('@' + $environment['SES_MIGRATOR_IMAGE_DIGEST'])) {
  Fail 'SES_MIGRATOR_IMAGE_DIGEST must be the digest of the image'
}
Ok 'environment and secrets: only the names of the migrator'

# ---- the connection: one host, verified TLS
$url = [regex]::Match($environment['FLYWAY_URL'], '\Ajdbc:mysql://([A-Za-z0-9._-]+)(:[0-9]{1,5})?/([A-Za-z0-9_]{1,64})\?([A-Za-z0-9_=&.:/~-]+)\z')
if (-not $url.Success) { Fail 'FLYWAY_URL must be jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY... (one host, no user, no #, no % and no +)' }
$allowedParameters = @('sslMode', 'trustCertificateKeyStoreUrl', 'trustCertificateKeyStoreType', 'trustCertificateKeyStorePassword', 'serverTimezone', 'connectionTimeZone',
  'useUnicode', 'characterEncoding', 'connectTimeout', 'tcpKeepAlive')
$seen = @{}
foreach ($pair in $url.Groups[4].Value.Split('&')) {
  $name = $pair.Split('=')[0]
  if ($allowedParameters -cnotcontains $name) { Fail 'FLYWAY_URL has a parameter that the migrator refuses' }
  if ($seen.ContainsKey($name)) { Fail "FLYWAY_URL has $name twice" }
  $seen[$name] = $pair.Substring([Math]::Min($name.Length + 1, $pair.Length))
}
if ($seen['sslMode'] -cne 'VERIFY_IDENTITY') { Fail 'FLYWAY_URL needs sslMode=VERIFY_IDENTITY' }
Ok 'connection: one host, sslMode=VERIFY_IDENTITY'

# ---- storage and log: the writable /tmp only, no EFS (Ops: and the EFS of the uploads, through its access point)
$volumes = @($td.volumes | Where-Object { $_ })
$volumeNames = (@($volumes | ForEach-Object { [string]$_.name } | Sort-Object) -join ',')
if ($Purpose -eq 'Ops') {
  if ($volumeNames -cne 'tmp,uploads') { Fail 'volumes must be exactly tmp and uploads' }
} elseif ($volumeNames -cne 'tmp') { Fail 'volumes must be exactly tmp (no EFS: the migrator does not touch the uploads)' }
$tmp = @($volumes | Where-Object { [string]$_.name -ceq 'tmp' })[0]
foreach ($field in @('efsVolumeConfiguration', 'dockerVolumeConfiguration', 'fsxWindowsFileServerVolumeConfiguration', 'configuredAtLaunch')) {
  if (Test-Given $tmp.$field) { Fail "volume tmp must not use $field" }
}
if (Test-Given $tmp.host.sourcePath) { Fail 'volume tmp must not use host.sourcePath' }
$mounts = @($c.mountPoints | Where-Object { $_ })
$tmpMount = @($mounts | Where-Object { [string]$_.sourceVolume -ceq 'tmp' })
if ($tmpMount.Count -ne 1 -or [string]$tmpMount[0].containerPath -cne '/tmp' -or $tmpMount[0].readOnly -eq $true -or ($Purpose -ne 'Ops' -and $mounts.Count -ne 1)) {
  Fail 'mountPoints must be exactly tmp on /tmp, writable'
}
if ($Purpose -eq 'Ops') {
  $uploads = @($volumes | Where-Object { [string]$_.name -ceq 'uploads' })[0]
  $efs = $uploads.efsVolumeConfiguration
  if (-not (Test-Given $efs)) { Fail 'volume uploads must use efsVolumeConfiguration' }
  if ([string]$efs.transitEncryption -cne 'ENABLED') { Fail 'volume uploads needs transitEncryption=ENABLED' }
  if ([string]$efs.authorizationConfig.iam -cne 'ENABLED') { Fail 'volume uploads needs authorizationConfig.iam=ENABLED' }
  if ((Test-Given $efs.rootDirectory) -and [string]$efs.rootDirectory -cne '/') { Fail 'volume uploads must not set rootDirectory (the access point decides the directory)' }
  if ($Mode -eq 'Actual' -and ([string]$efs.fileSystemId -cnotmatch '\Afs-[0-9a-f]{8,40}\z' -or [string]$efs.authorizationConfig.accessPointId -cnotmatch '\Afsap-[0-9a-f]{8,40}\z')) {
    Fail 'volume uploads needs fileSystemId and the access point of the uploads of the app'
  }
  if (-not (Test-Given $efs.authorizationConfig.accessPointId)) { Fail 'volume uploads needs the access point of the uploads of the app' }
  $uploadsMount = @($mounts | Where-Object { [string]$_.sourceVolume -ceq 'uploads' })
  if ($mounts.Count -ne 2 -or $uploadsMount.Count -ne 1 -or [string]$uploadsMount[0].containerPath -cne '/app/uploads' -or $uploadsMount[0].readOnly -eq $true) {
    Fail 'mountPoints must be exactly tmp on /tmp and uploads on /app/uploads, writable'
  }
}
if ([string]$c.logConfiguration.logDriver -cne 'awslogs') { Fail 'logConfiguration must use awslogs' }
foreach ($option in @('awslogs-group', 'awslogs-region', 'awslogs-stream-prefix')) {
  if (-not (Test-Given $c.logConfiguration.options.$option)) { Fail "logConfiguration needs $option" }
}
# A change of the database must not wait for the log: non-blocking with a buffer that holds every line of a run.
if ([string]$c.logConfiguration.options.mode -cne 'non-blocking' -or [string]$c.logConfiguration.options.'max-buffer-size' -cne '25m') {
  Fail 'logConfiguration needs mode=non-blocking and max-buffer-size=25m'
}
if (Test-Given $c.logConfiguration.secretOptions) { Fail 'logConfiguration must not use secretOptions' }
if ($Purpose -eq 'Ops') { Ok 'storage and log: /tmp, the EFS of the uploads, awslogs' } else { Ok 'storage and log: /tmp only, awslogs' }

# ---- the command examples of the template are commands that the migrator accepts
if ($Mode -eq 'Template') {
  $examples = @($td._commandExamples)
  if ($examples.Count -lt 1) { Fail 'the template needs _commandExamples' }
  foreach ($example in $examples) {
    if ($null -eq (Read-Command @($example) $TemplatePurposes[$Templates[$Purpose]])) { Fail 'a command example is not a command of the migrator' }
  }
  Ok 'command examples'
}
[Console]::Out.WriteLine("migrator task definition PASS (mode=$Mode, purpose=$Purpose)")
exit 0
