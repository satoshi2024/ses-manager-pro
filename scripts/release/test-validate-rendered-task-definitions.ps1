#Requires -Version 5.1
# Self-test of validate-rendered-task-definitions.ps1 (no AWS API calls): it copies the rendered definitions, breaks one thing at a time
# and expects exit code 1 with the reason. Render them first (see validate-rendered-task-definitions.ps1). Only the cases that need the
# validator of the migrator run it, with one definition, so the self-test is short. Windows PowerShell 5.1, or PowerShell 7.5 or later.
# Exit code 0 = every case behaved as expected, 1 = one did not.
param(
  [string]$Directory = 'target/cloudformation-rendered'
)

$ErrorActionPreference = 'Stop'
$source = (Resolve-Path $Directory).Path
$validator = (Resolve-Path (Join-Path $PSScriptRoot 'validate-rendered-task-definitions.ps1')).Path
$self = (Get-Process -Id $PID).Path
$work = Join-Path ([System.IO.Path]::GetTempPath()) ('ses-rendered-self-test-' + [guid]::NewGuid().ToString('N'))
$script:Count = 0
$script:Mismatched = New-Object System.Collections.Generic.List[string]

function Write-Json([string]$path, $value) {
  [System.IO.File]::WriteAllText($path, (ConvertTo-Json -InputObject $value -Depth 30), (New-Object System.Text.UTF8Encoding($false)))
}
function Read-Index([string]$path) {
  # Without the variable, Windows PowerShell 5.1 passes the whole array as one object.
  $parsed = Get-Content (Join-Path $path 'index.json') -Raw | ConvertFrom-Json
  return @($parsed)
}
# A copy of the rendered directory. With -Only, one definition and its entry.
function New-Copy([string]$only = '') {
  $path = Join-Path $work ([guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Force $path | Out-Null
  Copy-Item (Join-Path $source '*.json') $path
  if ($only) {
    Get-ChildItem -LiteralPath $path -Filter '*.json' -File | Where-Object { $_.Name -ne $only -and $_.Name -ne 'index.json' } | Remove-Item
    $kept = @(Read-Index $path | Where-Object { $_.file -eq $only })
    Write-Json (Join-Path $path 'index.json') $kept
  }
  return $path
}
function Expect([string]$name, [string]$path, [int]$exit, [string]$message) {
  $script:Count++
  $arguments = @('-NoProfile')
  if ($PSVersionTable.PSEdition -eq 'Desktop') { $arguments += @('-ExecutionPolicy', 'Bypass') }
  $arguments += @('-File', $validator, '-Directory', $path)
  $ErrorActionPreference = 'Continue'
  $output = (& $self @arguments 2>&1 | ForEach-Object { [string]$_ }) -join "`n"
  $code = $LASTEXITCODE
  $ErrorActionPreference = 'Stop'
  if ($code -eq $exit -and $output.Contains($message)) {
    Write-Host "OK  $name"
  } else {
    $script:Mismatched.Add($name)
    Write-Host "NG  $name (exit $code, expected $exit with '$message')"
    Write-Host $output
  }
}

$mismatch = 'FAIL index.json lists'
$migrator = 'migrator-first.json'
try {
  $total = @(Read-Index $source).Count
  if ($total -ne 9) {
    $script:Mismatched.Add('nine definitions')
    Write-Host "NG  index.json lists $total definitions, expected 9 (app 7, migrator 2)"
  }

  $path = New-Copy
  Set-Content -LiteralPath (Join-Path $path 'extra.json') -Value '{}'
  Expect 'a file that index.json does not list' $path 1 $mismatch

  $path = New-Copy
  $entries = @(Read-Index $path)
  Write-Json (Join-Path $path 'index.json') @($entries | Select-Object -Skip 1)
  Expect 'an entry lost from index.json' $path 1 $mismatch

  $path = New-Copy
  $entries = @(Read-Index $path)
  Write-Json (Join-Path $path 'index.json') @($entries | Select-Object -First 1)
  Expect 'only one entry left in index.json' $path 1 $mismatch

  $path = New-Copy
  Remove-Item (Join-Path $path $migrator)
  Expect 'a listed file that is missing' $path 1 $mismatch

  $path = New-Copy
  $entries = @(Read-Index $path)
  $entries[1].file = $entries[0].file
  Write-Json (Join-Path $path 'index.json') $entries
  Expect 'an entry given twice in place of another' $path 1 $mismatch

  $path = New-Copy
  $entries = @(Read-Index $path)
  $entries[0].file = $entries[0].file.ToUpperInvariant()
  Write-Json (Join-Path $path 'index.json') $entries
  Expect 'a file name in another case' $path 1 $mismatch

  $path = New-Copy
  Set-Content -LiteralPath (Join-Path $path 'index.json') -Value '[]'
  Expect 'an empty index.json' $path 1 $mismatch

  $path = New-Copy
  Remove-Item (Join-Path $path 'index.json')
  Expect 'no index.json' $path 1 'index.json'

  $path = New-Copy
  Get-ChildItem -LiteralPath $path -Filter '*.json' -File | Where-Object { $_.Name -ne 'index.json' } | Remove-Item
  Expect 'no definition at all' $path 1 $mismatch

  Expect 'one definition and its entry' (New-Copy $migrator) 0 'rendered task definitions: 1 passed, 0 failed'

  $path = New-Copy $migrator
  $entries = @(Read-Index $path)
  $entries[0].kind = 'other'
  Write-Json (Join-Path $path 'index.json') $entries
  Expect 'an unknown kind' $path 1 'unknown kind other'

  $path = New-Copy $migrator
  $definition = Get-Content (Join-Path $path $migrator) -Raw | ConvertFrom-Json
  $definition.containerDefinitions[0].command = @('verify')
  Write-Json (Join-Path $path $migrator) $definition
  Expect 'a definition that the validator refuses' $path 1 'rendered task definitions: 0 passed, 1 failed'

  $path = New-Copy $migrator
  $definition = Get-Content (Join-Path $path $migrator) -Raw | ConvertFrom-Json
  $entries = @(Read-Index $path)
  $entries[0].appExecutionRoleArn = $definition.executionRoleArn
  Write-Json (Join-Path $path 'index.json') $entries
  Expect 'the migrator with the execution role of the app' $path 1 'rendered task definitions: 0 passed, 1 failed'
} finally {
  Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host "rendered task definitions self-test on PowerShell $($PSVersionTable.PSVersion): $($script:Count) cases, $($script:Mismatched.Count) mismatched"
if ($script:Mismatched.Count -gt 0) { exit 1 }
exit 0
