#Requires -Version 5.1
# Static validation of the ECS task definition of the migrator image (one-off task) - no AWS API calls.
#
#   -Mode Template (default): checks infra/ecs/task-definition.migrator.json, the repository template whose values are placeholders.
#   -Mode Actual: checks a definition with real values (the JSON you register, or the output of
#     `aws ecs describe-task-definition`). No placeholder may remain and the image must be pinned by a registry digest.
#   -Purpose Application (default): the task of the business database. -Purpose Journal: the task of the hold record database; it
#     must not carry the initial password of the administrator nor the password of the app user.
#   -AppExecutionRoleArn <arn>: the execution role of the app task (required with -Mode Actual). The migrator must use another one,
#     because the execution role reads the secrets: the app must not be able to read the password of the migrator.
#
# The task definition of the app is checked by validate-task-definition.ps1, which refuses command and entryPoint: only this
# definition may set command, and only to the known words and options of the migrator. A failure names settings and states what was
# expected; it never prints the value of a setting. Exit code 0 = pass, 1 = fail.
param(
  [ValidateSet('Template', 'Actual')][string]$Mode = 'Template',
  [ValidateSet('Application', 'Journal')][string]$Purpose = 'Application',
  [string]$TaskDefinitionPath = '',
  [string]$AppExecutionRoleArn = ''
)

$ErrorActionPreference = 'Stop'
$TemplatePath = (Resolve-Path (Join-Path $PSScriptRoot '../task-definition.migrator.json')).Path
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
if (Test-Given $td.taskRoleArn) { Fail 'taskRoleArn must not be set: the migrator calls no AWS API' }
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

# ---- command: only the words and options of the migrator (no JVM option, nothing after the options)
$hostPattern = '[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?'
$optionPatterns = @{
  'mode' = '(fresh|upgrade)'; 'from-version' = '[0-9]{1,9}(\.[0-9]{1,9}){0,3}'; 'expect-host' = $hostPattern; 'expect-schema' = '[A-Za-z0-9_]{1,64}'
  'app-user' = '[A-Za-z0-9_.-]{1,32}'; 'app-db-host' = $hostPattern; 'app-server-uuid' = '[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}'
}
# The options of a command, or $null when the words are not a command of the migrator (options in any order, each at most once).
function Read-Command([object[]]$words, [string]$purpose) {
  if ($words.Count -eq 1 -and [string]$words[0] -ceq 'help') { return @{ 'command' = 'help' } }
  $names = @($words | Where-Object { -not ([string]$_).StartsWith('-') }) -join ' '
  $allowed = @{
    'migrate' = @('mode', 'expect-host', 'expect-schema', 'from-version', 'app-user'); 'verify' = @('mode', 'expect-host', 'expect-schema', 'app-user')
    'journal migrate' = @('mode', 'expect-host', 'expect-schema', 'app-db-host', 'app-server-uuid', 'from-version')
    'journal verify' = @('mode', 'expect-host', 'expect-schema', 'app-db-host', 'app-server-uuid')
  }
  if (-not $allowed.ContainsKey($names) -or ($names.StartsWith('journal ') -ne ($purpose -eq 'Journal'))) { return $null }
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
    if ($allowed[$names] -cnotcontains $name -or $result.ContainsKey($name) -or $match.Groups[2].Value -cnotmatch "\A$($optionPatterns[$name])\z") { return $null }
    $result[$name] = $match.Groups[2].Value
  }
  foreach ($name in $allowed[$names]) {
    if ($name -ceq 'app-user') { continue }
    if ($name -ceq 'from-version') {
      if (($result['mode'] -ceq 'upgrade') -ne $result.ContainsKey('from-version')) { return $null }
      continue
    }
    if (-not $result.ContainsKey($name)) { return $null }
  }
  return $result
}
$command = @($c.command | Where-Object { $null -ne $_ })
$parsed = Read-Command $command $Purpose
if ($null -eq $parsed) { Fail 'command must be a known command of the migrator (help, migrate, verify; journal migrate, journal verify for -Purpose Journal) with its options' }
if ($Mode -eq 'Template' -and ($command -join ' ') -cne 'help') { Fail 'the template command must be help (the real command is given at run-task)' }
Ok 'command: a known command of the migrator'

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
$allowedSecrets = @('FLYWAY_USER', 'FLYWAY_PASSWORD')
if ($Purpose -eq 'Application') { $allowedSecrets += @('ADMIN_INITIAL_PASSWORD', 'FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH', 'APP_DB_PASSWORD') }
foreach ($name in $secrets.Keys) {
  if ($allowedSecrets -cnotcontains $name) { Fail "secret $name must not be given to this task" }
  $arn = $secrets[$name]
  if ($Mode -eq 'Actual' -and $arn -cnotmatch '\Aarn:aws:(secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:|ssm:[a-z0-9-]+:[0-9]{12}:parameter/)\S+\z') {
    Fail "secret $name must be the ARN of a Secrets Manager secret or an SSM parameter"
  }
}
if (-not $environment.ContainsKey('FLYWAY_URL') -or $environment['FLYWAY_URL'] -eq '') { Fail 'environment FLYWAY_URL is required' }
foreach ($name in @('FLYWAY_USER', 'FLYWAY_PASSWORD')) {
  if (-not $secrets.ContainsKey($name)) { Fail "secret $name is required" }
}
if ($secrets.ContainsKey('ADMIN_INITIAL_PASSWORD') -and $secrets.ContainsKey('FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH')) {
  Fail 'give either ADMIN_INITIAL_PASSWORD or FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH, not both'
}
if ($parsed['command'] -ceq 'migrate' -and $parsed['mode'] -ceq 'fresh' -and -not ($secrets.ContainsKey('ADMIN_INITIAL_PASSWORD') -or $secrets.ContainsKey('FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH'))) {
  Fail 'migrate --mode=fresh needs ADMIN_INITIAL_PASSWORD or FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH'
}
if ($parsed.ContainsKey('app-user') -and -not $secrets.ContainsKey('APP_DB_PASSWORD')) { Fail '--app-user needs the secret APP_DB_PASSWORD' }
if ($environment.ContainsKey('SES_MIGRATOR_IMAGE_DIGEST') -and $Mode -eq 'Actual' -and -not ([string]$c.image).EndsWith('@' + $environment['SES_MIGRATOR_IMAGE_DIGEST'])) {
  Fail 'SES_MIGRATOR_IMAGE_DIGEST must be the digest of the image'
}
Ok 'environment and secrets: only the names of the migrator'

# ---- the connection: one host, the expected schema, verified TLS
$url = [regex]::Match($environment['FLYWAY_URL'], '\Ajdbc:mysql://([A-Za-z0-9._-]+)(:[0-9]{1,5})?/([A-Za-z0-9_]{1,64})\?([A-Za-z0-9_=&.:/~-]+)\z')
if (-not $url.Success) { Fail 'FLYWAY_URL must be jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY... (one host, no user, no #, no % and no +)' }
# The expected database is given as arguments at run-task by the person who runs it. When a definition already carries them, they must fit.
if ($parsed.ContainsKey('expect-host')) {
  $expected = if ($parsed['expect-host'] -match ':') { $parsed['expect-host'] } else { "$($parsed['expect-host']):3306" }
  $actual = if ($url.Groups[2].Value) { "$($url.Groups[1].Value)$($url.Groups[2].Value)" } else { "$($url.Groups[1].Value):3306" }
  if ($actual -ine $expected) { Fail 'the host and port of FLYWAY_URL must be --expect-host' }
  if ($url.Groups[3].Value -cne $parsed['expect-schema']) { Fail 'the schema of FLYWAY_URL must be --expect-schema' }
  if ($parsed.ContainsKey('app-db-host') -and (($parsed['app-db-host'] -split ':')[0] -ieq $url.Groups[1].Value)) { Fail 'the hold record database must not be on the host of the business database' }
}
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
Ok 'connection: one host, the expected schema, sslMode=VERIFY_IDENTITY'

# ---- storage and log: the writable /tmp only, no EFS
$volumes = @($td.volumes | Where-Object { $_ })
if ($volumes.Count -ne 1 -or [string]$volumes[0].name -cne 'tmp') { Fail 'volumes must be exactly tmp (no EFS: the migrator does not touch the uploads)' }
foreach ($field in @('efsVolumeConfiguration', 'dockerVolumeConfiguration', 'fsxWindowsFileServerVolumeConfiguration', 'configuredAtLaunch')) {
  if (Test-Given $volumes[0].$field) { Fail "volume tmp must not use $field" }
}
if (Test-Given $volumes[0].host.sourcePath) { Fail 'volume tmp must not use host.sourcePath' }
$mounts = @($c.mountPoints | Where-Object { $_ })
if ($mounts.Count -ne 1 -or [string]$mounts[0].sourceVolume -cne 'tmp' -or [string]$mounts[0].containerPath -cne '/tmp' -or $mounts[0].readOnly -eq $true) {
  Fail 'mountPoints must be exactly tmp on /tmp, writable'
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
Ok 'storage and log: /tmp only, awslogs'

# ---- the command examples of the template are commands that the migrator accepts
if ($Mode -eq 'Template') {
  $examples = @($td._commandExamples)
  if ($examples.Count -lt 1) { Fail 'the template needs _commandExamples' }
  foreach ($example in $examples) {
    $examplePurpose = if ([string](@($example)[0]) -ceq 'journal') { 'Journal' } else { 'Application' }
    if ($null -eq (Read-Command @($example) $examplePurpose)) { Fail 'a command example is not a command of the migrator' }
  }
  Ok 'command examples'
}
[Console]::Out.WriteLine("migrator task definition PASS (mode=$Mode)")
exit 0
