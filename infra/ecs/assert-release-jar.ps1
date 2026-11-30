#Requires -Version 5.1
<#
.SYNOPSIS
  Stops unless the JAR is the release JAR of `mvn -Prelease package` (ENT-AWS-P01). No Docker, no network.
.DESCRIPTION
  The image may carry only the release JAR: a plain `mvn package` JAR holds the development seed SQL, application-dev.yml and H2,
  and it starts with the dev profile. Checked: the manifest marker SES-Release-Artifact: true, no development assets, and with
  -ExpectedCommit the manifest commit. Works on Windows PowerShell 5.1 and PowerShell 7.
#>
param(
  [Parameter(Mandatory = $true)][string]$Path,
  [string]$ExpectedCommit = ''
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "release JAR not found: $Path (build it with mvn clean package -Prelease)" }
$full = (Resolve-Path -LiteralPath $Path).ProviderPath
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($full)
try {
  $names = @($zip.Entries | ForEach-Object { $_.FullName })
  $entry = $zip.GetEntry('META-INF/MANIFEST.MF')
  $manifest = ''
  if ($entry) {
    $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
    try { $manifest = $reader.ReadToEnd() } finally { $reader.Dispose() }
  }
} finally {
  $zip.Dispose()
}
# Main attributes only (up to the first empty line). The values are short, so they are never wrapped at 72 bytes.
$main = ($manifest -replace "`r`n", "`n") -split "`n`n", 2 | Select-Object -First 1
$attributes = @{}
foreach ($line in ($main -split "`n")) {
  $m = [regex]::Match($line, '^([A-Za-z0-9_-]+): (.*)$')
  if ($m.Success) { $attributes[$m.Groups[1].Value] = $m.Groups[2].Value }
}
if ($attributes['SES-Release-Artifact'] -cne 'true') {
  throw "not a release JAR (SES-Release-Artifact: true is missing in the manifest): $full. Build it with mvn clean package -Prelease"
}
$development = @($names | Where-Object { $_ -match '(^|/)db/migration-dev/' -or $_ -match '(^|/)application-dev\.yml$' -or $_ -match '(^|/)h2-[^/]*\.jar$' -or $_ -match '(^|/)META-INF/maven/' })
if ($development.Count -gt 0) { throw "the release JAR holds development assets: $(($development | Select-Object -First 5) -join ', ')" }
if ($ExpectedCommit -and $attributes['SES-Product-Commit'] -cne $ExpectedCommit) {
  throw "the release JAR was built from another commit: $($attributes['SES-Product-Commit']) (expected $ExpectedCommit)"
}
Write-Host "release JAR OK: $([System.IO.Path]::GetFileName($full)) version=$($attributes['SES-Product-Version']) commit=$($attributes['SES-Product-Commit'])"
