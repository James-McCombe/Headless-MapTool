# SPDX-License-Identifier: AGPL-3.0-or-later
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../Invoke-IsolatedCampaign.ps1')
. (Join-Path $PSScriptRoot 'MapToolDependencies.ps1')
. (Join-Path $PSScriptRoot 'StandaloneAcquisition.ps1')

function Assert-AcquisitionFailure([scriptblock] $Check, [string] $Diagnostic) {
    try { $null = & $Check }
    catch {
        if ($_.Exception.Message -notlike "*$Diagnostic*") { throw }
        return
    }
    throw "Expected failure: $Diagnostic"
}

function Assert-NoAcquisitionStages([string] $Directory) {
    if (@(Get-ChildItem -LiteralPath $Directory -Force -Filter '.acquire-*').Count) {
        throw 'Acquisition left a temporary stage.'
    }
}

$stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
$jobs = @()
try {
    $assets = Initialize-MapToolCacheDirectory (Join-Path $stage.Root 'cache with spaces/assets')
    $race = Initialize-MapToolCacheDirectory (Join-Path $stage.Root 'race/assets')
    $fixture = Join-Path $stage.Root 'fixture.jar'
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::Open($fixture, [IO.Compression.ZipArchiveMode]::Create)
    try { $null = $zip.CreateEntry('fixture') } finally { $zip.Dispose() }
    $entry = [pscustomobject]@{ name = 'MapTool-fixture.jar'; sha256 = (Get-FileHash -LiteralPath $fixture).Hash; manifestClassPath = @() }
    $dest = Join-Path $assets $entry.sha256

    Assert-AcquisitionFailure {
        Install-VerifiedStandaloneCacheAsset $assets $entry { param($file) [IO.File]::WriteAllText($file, 'wrong') }
    } 'Dependency identity mismatch'
    Assert-NoAcquisitionStages $assets
    if (Test-Path -LiteralPath $dest) { throw 'Bad bytes were promoted' }
    Assert-AcquisitionFailure {
        Install-VerifiedStandaloneCacheAsset $assets $entry {
            param($file)
            [IO.File]::WriteAllText($file, 'incomplete')
            throw 'synthetic interruption'
        }
    } 'before verification'
    Assert-NoAcquisitionStages $assets
    if (Test-Path -LiteralPath $dest) { throw 'Partial transfer was promoted' }

    $acquired = Install-VerifiedStandaloneCacheAsset $assets $entry {
        param($file)
        if (Test-Path -LiteralPath $dest) { throw 'Destination visible during transfer' }
        [IO.File]::Copy($fixture,$file,$false)
    }
    if ($acquired.Outcome -cne 'acquired' -or $acquired.Path -cne (Join-Path $dest $entry.name)) { throw 'Unexpected promoted asset' }
    $reused = Install-VerifiedStandaloneCacheAsset $assets $entry { throw 'Transfer must not run for a cache hit' }
    if ($reused.Outcome -cne 'reused' -or $reused.Path -cne $acquired.Path) { throw 'Verified cache entry was not reused' }
    [IO.File]::WriteAllText($acquired.Path, 'corrupt existing asset')
    Assert-AcquisitionFailure {
        Install-VerifiedStandaloneCacheAsset $assets $entry { throw 'Transfer must not repair an invalid entry' }
    } 'Dependency identity mismatch'
    if ([IO.File]::ReadAllText($acquired.Path) -cne 'corrupt existing asset') { throw 'Invalid cached bytes were overwritten' }

    $worker = {
        param($module,$stageRoot,$cache,$inputJar,$sha,$number)
        $ErrorActionPreference = 'Stop'
        . (Join-Path $module 'MapToolDependencies.ps1')
        . (Join-Path $module 'StandaloneAcquisition.ps1')
        $entry = [pscustomobject]@{name='MapTool-fixture.jar';sha256=$sha;manifestClassPath=@()}
        Install-VerifiedStandaloneCacheAsset $cache $entry {
            param($file)
            [IO.File]::Copy($inputJar,$file,$false)
            $other = 3 - $number
            [IO.File]::WriteAllText((Join-Path $stageRoot "ready-$number"), 'ready')
            $clock = [Diagnostics.Stopwatch]::StartNew()
            while (!(Test-Path -LiteralPath (Join-Path $stageRoot "ready-$other"))) {
                if ($clock.Elapsed.TotalSeconds -gt 15) { throw 'Concurrent validation barrier timed out' }
                Start-Sleep -Milliseconds 20
            }
        }
    }
    foreach ($number in 1,2) {
        $jobs += Start-Job -ScriptBlock $worker -ArgumentList $PSScriptRoot,$stage.Root,$race,$fixture,$entry.sha256,$number
    }
    $null = Wait-Job -Job $jobs -Timeout 40
    if (@($jobs | Where-Object State -CNE 'Completed').Count) { throw 'Concurrent acquisition workers did not complete' }
    $results = @(Receive-Job -Job $jobs)
    if (($results.Outcome | Sort-Object) -join ',' -cne 'acquired,concurrent-reuse' -or $results[0].Path -cne $results[1].Path) {
        throw 'Expected one promotion and one verified concurrent reuse'
    }
    Assert-NoAcquisitionStages $assets
    Assert-NoAcquisitionStages $race
    Assert-AcquisitionFailure {
        & (Join-Path $PSScriptRoot 'Install-MapToolStandalone.ps1') -Target 1.18.9 -LockId ('0'*64) -CacheRoot $assets
    } 'only the approved standalone'
    Write-Host 'PASS acquisition, hash rejection, interruption, immutable reuse, concurrent promotion, cleanup and exact selection'
} finally {
    foreach ($job in $jobs) {
        if ($job.State -in @('Running', 'NotStarted')) { Stop-Job -Job $job }
        Remove-Job -Job $job
    }
    Remove-IsolatedCampaignStage $stage.Root $stage.Parent
}
