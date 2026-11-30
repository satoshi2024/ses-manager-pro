#Requires -Version 5.1
# Runs the task definition validators on the task definitions that CloudFormationTaskDefinitionTest renders from
# infra/aws/cloudformation/30-app.yaml (no AWS API calls). Render them first:
#   mvn -B test "-Dtest=CloudFormationTaskDefinitionTest"
# It writes target/cloudformation-rendered/index.json and one JSON per parameter set (CI passes them from the fast-test job). The
# first-start definitions carry a deadline 20 hours ahead of the test run, so validate them before that.
#
# Run it with Windows PowerShell 5.1, or PowerShell 7.5 or later (validate-task-definition.ps1 needs it for the deadline).
# Exit code 0 = every definition passed, 1 = one failed, nothing was validated, or index.json and the files do not match.
# Self-test: test-validate-rendered-task-definitions.ps1
param(
  [string]$Directory = 'target/cloudformation-rendered'
)

$ErrorActionPreference = 'Stop'
$offline = Join-Path (Join-Path (Join-Path (Join-Path $PSScriptRoot '..') '..') 'infra') 'ecs'
$offline = Join-Path $offline 'offline'
$appValidator = (Resolve-Path (Join-Path $offline 'validate-task-definition.ps1')).Path
$migratorValidator = (Resolve-Path (Join-Path $offline 'validate-migrator-task-definition.ps1')).Path
$self = (Get-Process -Id $PID).Path
$evidence = Join-Path ([System.IO.Path]::GetTempPath()) ('ses-rendered-task-definitions-' + [guid]::NewGuid().ToString('N'))

$index = Get-Content (Join-Path $Directory 'index.json') -Raw | ConvertFrom-Json
# Every definition that was rendered is listed, and every listed one is there: a list that lost an entry must not pass.
$listed = @(@($index) | ForEach-Object { [string]$_.file } | Sort-Object)
$present = @(Get-ChildItem -LiteralPath $Directory -Filter '*.json' -File | Where-Object { $_.Name -ne 'index.json' } | ForEach-Object { $_.Name } | Sort-Object)
if ($listed.Count -eq 0 -or $listed.Count -ne $present.Count -or ($listed -join '|') -cne ($present -join '|')) {
  Write-Host "FAIL index.json lists $($listed.Count) definitions [$($listed -join ', ')], the directory has $($present.Count) [$($present -join ', ')]"
  exit 1
}
$failed = 0
$passed = 0
foreach ($entry in @($index)) {
  $file = (Resolve-Path (Join-Path $Directory $entry.file)).Path
  $arguments = @('-NoProfile')
  if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
  if ($entry.kind -eq 'app') {
    $arguments += @('-File', $appValidator, '-Mode', 'Actual', '-Phase', $entry.phase, '-Scheduler', $entry.scheduler,
      '-TaskDefinitionPath', $file, '-EvidenceRoot', (Join-Path $evidence $entry.file), '-SkipInlineNegativeSelfTest')
  } elseif ($entry.kind -eq 'migrator') {
    $arguments += @('-File', $migratorValidator, '-Mode', 'Actual', '-TaskDefinitionPath', $file,
      '-AppExecutionRoleArn', $entry.appExecutionRoleArn)
  } else {
    Write-Host "FAIL $($entry.file): unknown kind $($entry.kind)"
    $failed++
    continue
  }
  # A native command that writes to stderr must not stop the loop: only the exit code decides.
  $ErrorActionPreference = 'Continue'
  $output = & $self @arguments 2>&1 | ForEach-Object { [string]$_ }
  $exit = $LASTEXITCODE
  $ErrorActionPreference = 'Stop'
  if ($exit -eq 0) {
    $passed++
    Write-Host "PASS $($entry.file)"
  } else {
    $failed++
    Write-Host "FAIL $($entry.file) (exit $exit)"
    $output | Select-Object -Last 15 | ForEach-Object { Write-Host "  $_" }
  }
}
Remove-Item $evidence -Recurse -Force -ErrorAction SilentlyContinue
Write-Host "rendered task definitions: $passed passed, $failed failed"
if ($failed -gt 0 -or $passed -ne $listed.Count) { exit 1 }
exit 0
