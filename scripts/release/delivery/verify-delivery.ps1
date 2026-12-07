#Requires -Version 5.1
<#
.SYNOPSIS
  Checks that the delivered package is unchanged since the product supplier made it (Windows PowerShell 5.1 and PowerShell 7).
.DESCRIPTION
  Run it in the extracted directory:
    powershell -ExecutionPolicy Bypass -File verify-delivery.ps1 -PublicKey <file> -PublicKeySha256 <64 hex digits>
  It checks the signature of SHA256SUMS, the checksum of every file, and that there is no file outside the list.
  The public key and its fingerprint must come by another way than this package. The signature needs openssl 3.0 or later
  (Git for Windows has it); without openssl, check the signature with verify-delivery.sh in CloudShell or Git Bash instead.
  Exit code: 0 = unchanged, 1 = changed (do not use it), 2 = wrong arguments or tools (not checked).
#>
param(
  [string]$PublicKey = '',
  [string]$PublicKeySha256 = '',
  [switch]$AllowUnsignedTrial,
  [string]$OpenSsl = ''
)

$ErrorActionPreference = 'Stop'

function Stop-Check([int]$Code, [string]$Message) {
  Write-Host ''
  Write-Host "STOPPED: $Message"
  if ($Code -eq 1) {
    Write-Host 'Do not use this package. If a new copy gives the same result, contact the product supplier.'
  }
  exit $Code
}

function Get-Sha256([string]$Path) {
  $algorithm = [System.Security.Cryptography.SHA256]::Create()
  $stream = [System.IO.File]::OpenRead($Path)
  try { $hash = $algorithm.ComputeHash($stream) } finally { $stream.Dispose(); $algorithm.Dispose() }
  return -join ($hash | ForEach-Object { $_.ToString('x2') })
}

function Find-OpenSsl {
  if ($OpenSsl) { return $OpenSsl }
  $candidates = @()
  $command = Get-Command openssl -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($command) { $candidates += $command.Source }
  foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)) {
    if (-not $base) { continue }
    foreach ($tail in @('Git\mingw64\bin\openssl.exe', 'Git\usr\bin\openssl.exe', 'Programs\Git\mingw64\bin\openssl.exe')) {
      $candidates += (Join-Path $base $tail)
    }
  }
  foreach ($candidate in $candidates) { if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate } }
  return ''
}

# Runs openssl without a shell and returns its exit code. The output files are bytes, so nothing is decoded on the way.
function Invoke-OpenSsl([string]$Program, [string[]]$Arguments) {
  $info = New-Object System.Diagnostics.ProcessStartInfo
  $info.FileName = $Program
  $info.Arguments = (($Arguments | ForEach-Object { '"' + $_ + '"' }) -join ' ')
  $info.UseShellExecute = $false
  $info.RedirectStandardOutput = $true
  $info.RedirectStandardError = $true
  $process = [System.Diagnostics.Process]::Start($info)
  $errors = $process.StandardError.ReadToEndAsync()
  $output = $process.StandardOutput.ReadToEnd()
  $process.WaitForExit()
  $null = $errors.Result
  return [pscustomobject]@{ ExitCode = $process.ExitCode; Output = $output }
}

# An argument this script does not know is a mistake: stop before checking anything (as verify-delivery.sh does).
if ($args.Count -gt 0) { Stop-Check 2 "Unknown argument: $($args[0])" }

$root = (Resolve-Path -LiteralPath $PSScriptRoot).ProviderPath
$sums = Join-Path $root 'SHA256SUMS'
$signature = Join-Path $root 'SHA256SUMS.sig'
if (-not (Test-Path -LiteralPath $sums -PathType Leaf)) { Stop-Check 1 'SHA256SUMS is missing.' }

# 1. The signature of the list
if (Test-Path -LiteralPath $signature) {
  if ($AllowUnsignedTrial) { Stop-Check 2 'This package is signed: check it with the public key, without -AllowUnsignedTrial.' }
  if (-not $PublicKey -or -not $PublicKeySha256) { Stop-Check 2 'Give both -PublicKey and -PublicKeySha256 (received by another way than this package).' }
  $fingerprint = $PublicKeySha256.ToLowerInvariant()
  if ($fingerprint -cnotmatch '\A[0-9a-f]{64}\z') { Stop-Check 2 '-PublicKeySha256 is 64 hexadecimal digits.' }
  if (-not (Test-Path -LiteralPath $PublicKey -PathType Leaf)) { Stop-Check 2 "The public key file is missing: $PublicKey" }
  $key = (Resolve-Path -LiteralPath $PublicKey).ProviderPath
  $program = Find-OpenSsl
  if (-not $program) { Stop-Check 2 'openssl is missing. Install Git for Windows, or run verify-delivery.sh in CloudShell.' }
  $version = (Invoke-OpenSsl $program @('version')).Output
  $match = [regex]::Match($version, '\AOpenSSL (\d+)\.')
  if (-not $match.Success -or [int]$match.Groups[1].Value -lt 3) { Stop-Check 2 "openssl 3.0 or later is needed (found: $($version.Trim()))." }
  $der = [System.IO.Path]::GetTempFileName()
  try {
    $read = Invoke-OpenSsl $program @('pkey', '-pubin', '-in', $key, '-outform', 'DER', '-out', $der)
    if ($read.ExitCode -ne 0) { Stop-Check 2 'The public key file cannot be read.' }
    $actual = Get-Sha256 $der
  } finally {
    [System.IO.File]::Delete($der)
  }
  if ($actual -cne $fingerprint) { Stop-Check 2 "The fingerprint of the public key differs (this file: $actual). Check the key and the fingerprint you received." }
  $verified = Invoke-OpenSsl $program @('pkeyutl', '-verify', '-pubin', '-inkey', $key, '-rawin', '-in', $sums, '-sigfile', $signature)
  if ($verified.ExitCode -ne 0) { Stop-Check 1 'The signature is not valid.' }
  Write-Host 'OK signature: the list (SHA256SUMS) was signed with the key that belongs to the public key.'
} elseif ($AllowUnsignedTrial) {
  Write-Host 'NOTE: this is an unsigned trial package. Do not use it in production.'
} else {
  Stop-Check 1 'The signature (SHA256SUMS.sig) is missing.'
}

# 2. The list names only plain files below this directory
$text = [System.IO.File]::ReadAllText($sums, [System.Text.Encoding]::ASCII)
if ($text.Length -eq 0) { Stop-Check 1 'SHA256SUMS is empty.' }
$listed = New-Object 'System.Collections.Generic.Dictionary[string,string]' ([System.StringComparer]::Ordinal)
foreach ($line in ($text.TrimEnd("`n") -split "`n")) {
  $row = [regex]::Match($line, '\A([0-9a-f]{64})  ([A-Za-z0-9][A-Za-z0-9._-]*(?:/[A-Za-z0-9][A-Za-z0-9._-]*)*)\z')
  if (-not $row.Success) { Stop-Check 1 'A line of SHA256SUMS has a wrong form.' }
  if ($listed.ContainsKey($row.Groups[2].Value)) { Stop-Check 1 "SHA256SUMS lists a name twice: $($row.Groups[2].Value)" }
  $listed.Add($row.Groups[2].Value, $row.Groups[1].Value)
}

# 3. No file outside the list, no link
foreach ($item in @(Get-ChildItem -LiteralPath $root -Recurse -Force)) {
  if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { Stop-Check 1 "There is a link: $($item.Name)" }
  if ($item.PSIsContainer) { continue }
  $name = $item.FullName.Substring($root.TrimEnd('\', '/').Length + 1).Replace('\', '/')
  if ($name -ceq 'SHA256SUMS' -or $name -ceq 'SHA256SUMS.sig') { continue }
  if (-not $listed.ContainsKey($name)) { Stop-Check 1 "A file is not in the list: $name" }
}

# 4. The checksum of every file
foreach ($name in $listed.Keys) {
  $path = Join-Path $root $name
  if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { Stop-Check 1 "A file of the list is missing: $name" }
  if ((Get-Sha256 $path) -cne $listed[$name]) { Stop-Check 1 "A file differs from the list: $name" }
}
Write-Host "OK checksum: $($listed.Count) files are the same as in the list."

# 5. The version, to compare with the notice you received
$manifest = [System.IO.File]::ReadAllText((Join-Path $root 'release-manifest.json'), [System.Text.Encoding]::UTF8) | ConvertFrom-Json
if ($manifest.trial -and -not $AllowUnsignedTrial) { Stop-Check 1 'The package is signed, but its content is a trial.' }
if (-not $manifest.trial -and $AllowUnsignedTrial) { Stop-Check 1 'This is a formal delivery, but the signature (SHA256SUMS.sig) is missing.' }
Write-Host "Version: $($manifest.version) ($($manifest.commit))"
if ($AllowUnsignedTrial) {
  Write-Host 'Done (trial; the signature was not checked).'
} else {
  Write-Host 'Done. This package is unchanged since the product supplier made it.'
}
exit 0
