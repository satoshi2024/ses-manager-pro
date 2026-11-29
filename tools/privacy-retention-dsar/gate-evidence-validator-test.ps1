[CmdletBinding()]
param()

# Tests the behaviour of gate-evidence-validator.ps1. A pass of this script means the VALIDATOR behaves as specified;
# it does NOT mean this repository passes the DEV gate. The DEV_ONLY_AUTHORIZED result below comes from a fixture
# (a stub coverage result with no structural gap and a temporary git repository). The state of this repository is
# evaluated separately and printed last (independent recheck pr134-136 P2-136-1).

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$validator = Join-Path $PSScriptRoot 'gate-evidence-validator.ps1'
$specDir = Join-Path $root '.kiro\specs\privacy-retention-dsar'

$tempBase = Join-Path ([System.IO.Path]::GetTempPath()) ("ses-nf07-gate-test-" + [guid]::NewGuid().ToString('N'))
$tempOrigin = Join-Path $tempBase 'origin.git'
$tempWorktree = Join-Path $tempBase 'worktree'
$stubCoverage = Join-Path $tempBase 'stub-coverage.ps1'

try {
    New-Item -ItemType Directory -Force -Path $tempWorktree | Out-Null
    & git init --bare $tempOrigin *> $null
    if ($LASTEXITCODE -ne 0) { throw 'failed to init temp bare origin' }

    & git -C $tempWorktree init *> $null
    & git -C $tempWorktree config user.email 'fixture@example.invalid'
    & git -C $tempWorktree config user.name 'Fixture'
    & git -C $tempWorktree checkout -b 'codex/privacy-retention-dsar' *> $null
    [System.IO.File]::WriteAllText((Join-Path $tempWorktree 'README.txt'), "fixture`n", [System.Text.Encoding]::ASCII)
    & git -C $tempWorktree add README.txt *> $null
    & git -C $tempWorktree commit -m 'fixture' *> $null
    & git -C $tempWorktree remote add origin $tempOrigin *> $null
    & git -C $tempWorktree push -u origin 'codex/privacy-retention-dsar' *> $null
    if ($LASTEXITCODE -ne 0) { throw 'failed to push fixture branch to temp origin' }

    # The stub reports a fixed unknown-policy count (a fixture value, unrelated to this repository) and the structural
    # gap given by the two placeholders.
    $stubUnknown = 7
    $stubTemplate = @'
$obj = [ordered]@{
    status = 'COVERAGE_EXPLICIT_POLICY_UNKNOWN'
    privacyCatalogUnclassifiedTableCount = __UNCLASSIFIED__
    privacyCatalogUnknownTableCount = __UNKNOWN__
    sourceCoverageUnmappedTableCount = __UNMAPPED__
    sourceCoverageMissingColumnCount = 0
    sourceCoverageExtraColumnCount = 0
    providerCoverageMissingCount = 0
    sourceCoverageExtraProviderCount = 0
    entityCoverageMissingCount = 0
}
$obj | ConvertTo-Json -Depth 5
'@
    function Write-StubCoverage([string]$Path, [int]$Unclassified, [int]$Unmapped) {
        $text = $stubTemplate.Replace('__UNCLASSIFIED__', [string]$Unclassified).Replace('__UNMAPPED__', [string]$Unmapped).Replace('__UNKNOWN__', [string]$stubUnknown)
        [System.IO.File]::WriteAllText($Path, $text + "`n", [System.Text.Encoding]::ASCII)
    }
    Write-StubCoverage -Path $stubCoverage -Unclassified 0 -Unmapped 0

    # 1. Closed structural coverage + matching DEV branch fixture -> exit 0 DEV_ONLY_AUTHORIZED_REQUIRES_INDEPENDENT_REVIEW
    $output = & pwsh -NoProfile -File $validator `
        -GateMode DEV_0_D0 `
        -WorktreePath $tempWorktree `
        -DevEvidencePath (Join-Path $specDir 'dev-gate-evidence.json') `
        -InventoryPath (Join-Path $specDir 'pii-inventory.md') `
        -SourceCoveragePath (Join-Path $specDir 'source-coverage.md') `
        -CoverageScriptPath $stubCoverage `
        -PlanPath (Join-Path $specDir 'plan.md') `
        -TasksPath (Join-Path $specDir 'tasks.md') `
        -ReviewLedgerPath (Join-Path $specDir 'review-ledger.md') 2>&1 | Out-String
    $exitCode = $LASTEXITCODE

    if ($exitCode -ne 0) {
        throw "expected DEV-only authorization exit code 0, got $exitCode`n$output"
    }
    $result = $output | ConvertFrom-Json
    if ($result.status -ne 'DEV_ONLY_AUTHORIZED_REQUIRES_INDEPENDENT_REVIEW') {
        throw "expected DEV_ONLY_AUTHORIZED_REQUIRES_INDEPENDENT_REVIEW, got $($result.status)"
    }
    if ($result.devScopeAuthorized -ne $true -or $result.canStartDevOnlyScope -ne $true) {
        throw 'DEV-only decision must authorize only the explicitly scoped development work'
    }
    if ($result.canStartF1M -ne $false -or $result.canEnableProductionDisposition -ne $false -or $result.canCallExternalProvider -ne $false -or $result.canCreatePullRequest -ne $false) {
        throw 'a blocked evidence packet must not authorize F1-M, production disposition, provider calls, or PR creation'
    }
    if ($result.providerCallCount -ne 0 -or $result.writeCount -ne 0 -or $result.coverage.privacyCatalogUnknownTableCount -ne $stubUnknown) {
        throw 'DEV-only validator must remain read-only and report the Full policy blocker'
    }
    if (@($result.blockers).Count -ne 0) {
        throw "unexpected DEV-only blockers: $($result.blockers | ConvertTo-Json -Compress)"
    }

    # 1b. Fixtures with a structural gap (a table missing from the catalog, or a table not mapped in source-coverage)
    #     -> exit 2 HARD_STOP with STRUCTURAL_COVERAGE_NOT_CLOSED. Both outcomes of the validator are covered by
    #     fixtures, so the checks do not depend on the state of this repository.
    foreach ($gap in @(@{ Unclassified = 3; Unmapped = 0 }, @{ Unclassified = 0; Unmapped = 5 })) {
        $gapCoverage = Join-Path $tempBase ("stub-coverage-gap-{0}-{1}.ps1" -f $gap.Unclassified, $gap.Unmapped)
        Write-StubCoverage -Path $gapCoverage -Unclassified $gap.Unclassified -Unmapped $gap.Unmapped
        $gapOutput = & pwsh -NoProfile -File $validator `
            -GateMode DEV_0_D0 `
            -WorktreePath $tempWorktree `
            -DevEvidencePath (Join-Path $specDir 'dev-gate-evidence.json') `
            -InventoryPath (Join-Path $specDir 'pii-inventory.md') `
            -SourceCoveragePath (Join-Path $specDir 'source-coverage.md') `
            -CoverageScriptPath $gapCoverage `
            -PlanPath (Join-Path $specDir 'plan.md') `
            -TasksPath (Join-Path $specDir 'tasks.md') `
            -ReviewLedgerPath (Join-Path $specDir 'review-ledger.md') 2>&1 | Out-String
        $gapExitCode = $LASTEXITCODE
        if ($gapExitCode -ne 2) {
            throw "expected structural-gap fixture hard-stop exit code 2 (unclassified=$($gap.Unclassified), unmapped=$($gap.Unmapped)), got $gapExitCode`n$gapOutput"
        }
        $gapResult = $gapOutput | ConvertFrom-Json
        if (@($gapResult.blockers.code) -notcontains 'STRUCTURAL_COVERAGE_NOT_CLOSED') {
            throw "structural-gap fixture (unclassified=$($gap.Unclassified), unmapped=$($gap.Unmapped)) must produce STRUCTURAL_COVERAGE_NOT_CLOSED"
        }
        if ($gapResult.devScopeAuthorized -ne $false -or $gapResult.canStartDevOnlyScope -ne $false) {
            throw 'a structural gap must not authorize the DEV-only scope'
        }
    }

    # 2. Live repository, read-only. The expected outcome follows from the coverage the validator reports, not from a
    #    hard-coded count: a structural gap must give exit 2 with STRUCTURAL_COVERAGE_NOT_CLOSED, no gap must not give
    #    that blocker, and the unknown-policy count must equal the UNKNOWN/BLOCKED rows of pii-inventory.md.
    $liveOutput = & pwsh -NoProfile -File $validator `
        -GateMode DEV_0_D0 `
        -AllowDetachedReviewWorktree `
        -WorktreePath $root 2>&1 | Out-String
    $liveExitCode = $LASTEXITCODE
    $liveResult = $liveOutput | ConvertFrom-Json
    if ($null -eq $liveResult.coverage) {
        throw "live repository check did not return a coverage result (exit $liveExitCode)`n$liveOutput"
    }
    function Get-CoverageCount([string]$Name) {
        $property = $liveResult.coverage.PSObject.Properties[$Name]
        if ($null -eq $property) { throw "live coverage result has no $Name" }
        return [int]$property.Value
    }
    $liveUnclassified = Get-CoverageCount 'privacyCatalogUnclassifiedTableCount'
    $liveUnmapped = Get-CoverageCount 'sourceCoverageUnmappedTableCount'
    $liveUnknown = Get-CoverageCount 'privacyCatalogUnknownTableCount'
    $liveStructuralGaps = $liveUnclassified
    foreach ($name in @('sourceCoverageUnmappedTableCount', 'sourceCoverageMissingColumnCount', 'sourceCoverageExtraColumnCount',
            'providerCoverageMissingCount', 'sourceCoverageExtraProviderCount', 'entityCoverageMissingCount')) {
        $liveStructuralGaps += Get-CoverageCount $name
    }
    $liveBlockers = @($liveResult.blockers | ForEach-Object { [string]$_.code })
    $liveStructuralBlocked = $liveBlockers -contains 'STRUCTURAL_COVERAGE_NOT_CLOSED'
    if ($liveStructuralGaps -gt 0) {
        if ($liveExitCode -ne 2 -or -not $liveStructuralBlocked) {
            throw "live repository has structural gaps ($liveStructuralGaps) and must hard-stop (exit 2) with STRUCTURAL_COVERAGE_NOT_CLOSED, got exit $liveExitCode`n$liveOutput"
        }
    }
    elseif ($liveStructuralBlocked) {
        throw 'live repository without structural gaps must not produce STRUCTURAL_COVERAGE_NOT_CLOSED'
    }
    if ($liveResult.providerCallCount -ne 0 -or $liveResult.writeCount -ne 0) {
        throw 'live repository check must remain read-only'
    }
    $inventoryText = [System.IO.File]::ReadAllText((Join-Path $specDir 'pii-inventory.md'))
    $inventoryUnknown = @([regex]::Matches($inventoryText, '(?m)^\| DB-[0-9]{3}.*catalogState=UNKNOWN/BLOCKED')).Count
    if ($liveUnknown -ne $inventoryUnknown) {
        throw "live unknown-policy table count ($liveUnknown) must equal the UNKNOWN/BLOCKED rows of pii-inventory.md ($inventoryUnknown)"
    }
}
finally {
    if (Test-Path -LiteralPath $tempBase) {
        Remove-Item -LiteralPath $tempBase -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$missingEvidencePath = Join-Path $PSScriptRoot 'gate-evidence-not-present.json'
if (Test-Path -LiteralPath $missingEvidencePath) {
    throw "test requires an absent evidence path: $missingEvidencePath"
}
$missingOutput = & pwsh -NoProfile -File $validator `
    -GateMode DEV_0_D0 `
    -AllowDetachedReviewWorktree `
    -DevEvidencePath $missingEvidencePath `
    -WorktreePath $root 2>&1 | Out-String
$missingExitCode = $LASTEXITCODE
if ($missingExitCode -ne 2) {
    throw "expected missing-DEV-evidence hard-stop exit code 2, got $missingExitCode`n$missingOutput"
}
$missingResult = $missingOutput | ConvertFrom-Json
if (@($missingResult.blockers.code) -notcontains 'DEV_GATE_EVIDENCE_MISSING') {
    throw 'missing DEV evidence file must produce DEV_GATE_EVIDENCE_MISSING'
}

$fullOutput = & pwsh -NoProfile -File $validator `
    -GateMode FULL_FEATURE_PRODUCTION `
    -AllowDetachedReviewWorktree `
    -EvidencePath $missingEvidencePath `
    -WorktreePath $root 2>&1 | Out-String
$fullExitCode = $LASTEXITCODE
if ($fullExitCode -ne 2) {
    throw "expected missing-Full-evidence hard-stop exit code 2, got $fullExitCode`n$fullOutput"
}
$fullResult = $fullOutput | ConvertFrom-Json
foreach ($code in @('DECISION_EVIDENCE_MISSING', 'APPROVED_POLICY_SCOPE_MISSING', 'PRIVACY_OWNER_MISSING', 'APPROVED_BASE_MISSING', 'POLICY_CATALOG_NOT_CLOSED')) {
    if (@($fullResult.blockers.code) -notcontains $code) {
        throw "missing expected Full blocker code: $code"
    }
}

Write-Output 'gate-evidence-validator-test: validator behaviour checks PASS (fixtures: closed coverage -> DEV_ONLY_AUTHORIZED, structural gap -> HARD_STOP; missing evidence -> HARD_STOP)'
Write-Output 'NOTE: the DEV_ONLY_AUTHORIZED result above is a fixture (stub coverage, temporary git repository). It is not the state of this repository.'
Write-Output ("this repository (DEV_0_D0, read-only): exit={0}, blockers={1}" -f $liveExitCode, ($liveBlockers -join ','))
Write-Output ("this repository coverage: tables missing from pii-inventory={0}, tables not mapped in source-coverage={1}, structural gaps in total={2}, registered tables with unknown policy={3}" -f $liveUnclassified, $liveUnmapped, $liveStructuralGaps, $liveUnknown)
if ($liveStructuralBlocked) {
    Write-Output 'THIS REPOSITORY: STRUCTURAL_COVERAGE_NOT_CLOSED (DEV gate HARD_STOP)'
}
else {
    Write-Output ("THIS REPOSITORY: structural coverage closed; DEV gate status={0}" -f $liveResult.status)
}
