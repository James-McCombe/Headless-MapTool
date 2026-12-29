# SPDX-License-Identifier: AGPL-3.0-or-later
param([switch] $VerifyStage5ABaseline)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../Invoke-IsolatedCampaign.ps1')
. (Join-Path $PSScriptRoot 'MapToolDependencies.ps1')

function New-DependencyTestJar([string] $Path, [string] $ClassPath = '') {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open($Path, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $entry = $archive.CreateEntry('META-INF/MANIFEST.MF')
        $writer = [IO.StreamWriter]::new($entry.Open())
        try {
            $writer.WriteLine('Manifest-Version: 1.0')
            if ($ClassPath) { $writer.WriteLine("Class-Path: $ClassPath") }
            $writer.WriteLine()
        } finally { $writer.Dispose() }
    } finally { $archive.Dispose() }
}

function Assert-DependencyRejection([scriptblock] $Check, [string] $Reason) {
    try { $null = & $Check }
    catch {
        if ($_.Exception.Message -notlike "*$Reason*") { throw }
        return
    }
    throw "Expected rejection: $Reason"
}

function Write-DependencyTestLock($Lock, [string] $Catalog, [string] $Id) {
    $Lock | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $Catalog "$Id.json") -Encoding UTF8
}

$stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
try {
    $catalog = (New-Item -ItemType Directory -Path (Join-Path $stage.Root 'catalog')).FullName
    $cache = (New-Item -ItemType Directory -Path (Join-Path $stage.Root 'external cache')).FullName
    $inputs = (New-Item -ItemType Directory -Path (Join-Path $stage.Root 'inputs')).FullName
    New-DependencyTestJar (Join-Path $inputs 'maptool.jar')
    New-DependencyTestJar (Join-Path $inputs 'z.jar') "b.jar `r`n legacy.jar"
    New-DependencyTestJar (Join-Path $inputs 'b.jar')

    $lock = [pscustomobject]@{
        schemaVersion = 1
        lockId = ''
        target = [pscustomobject]@{kind='release'; version='1.18.9'; upstreamRevision='a'*40}
        requirements = [pscustomobject]@{javaMajor=21}
        standalone = [pscustomobject]@{name='maptool.jar'; sha256=(Get-FileHash (Join-Path $inputs 'maptool.jar')).Hash; manifestClassPath=@()}
        companions = @(
            [pscustomobject]@{ordinal=1; name='z.jar'; sha256=(Get-FileHash (Join-Path $inputs 'z.jar')).Hash; manifestClassPath=@(
                [pscustomobject]@{name='b.jar'; expected='locked-companion'}
                [pscustomobject]@{name='legacy.jar'; expected='absent'}
            )}
            [pscustomobject]@{ordinal=2; name='b.jar'; sha256=(Get-FileHash (Join-Path $inputs 'b.jar')).Hash; manifestClassPath=@()}
        )
    }
    $id = Get-MapToolDependencyLockId $lock
    $lock.lockId = $id
    Write-DependencyTestLock $lock $catalog $id
    $roundTrip = Get-Content -LiteralPath (Join-Path $catalog "$id.json") -Raw | ConvertFrom-Json
    $roundTrip | Add-Member -NotePropertyName acquisition -NotePropertyValue @{status='pending'}
    if ((Get-MapToolDependencyLockId $roundTrip) -cne $id) { throw 'Lock identity changed with JSON round trip or acquisition metadata' }

    $base = Join-Path $cache 'maptool/1.18.9'
    $asset = (New-Item -ItemType Directory -Path (Join-Path $base "assets/$($lock.standalone.sha256)") -Force).FullName
    $companions = (New-Item -ItemType Directory -Path (Join-Path $base "dependencies/$id/companions") -Force).FullName
    Copy-Item -LiteralPath (Join-Path $inputs 'maptool.jar') -Destination $asset
    foreach ($entry in $lock.companions) { Copy-Item -LiteralPath (Join-Path $inputs $entry.name) -Destination $companions }
    $argsForLock = @{TargetKind='release';Target='1.18.9';LockId=$id;CacheRoot=$cache;LockDirectory=$catalog}
    $resolved = Resolve-MapToolDependencies @argsForLock
    if (($resolved.Companions | ForEach-Object { Split-Path -Leaf $_ }) -join ',' -cne 'z.jar,b.jar' -or
        $resolved.ClassPath -cne (@((Join-Path $asset 'maptool.jar'), (Join-Path $companions 'z.jar'), (Join-Path $companions 'b.jar')) -join ';')) {
        throw 'Expected exact classpath order at the configured cache root'
    }
    Assert-DependencyRejection { Resolve-MapToolDependencies -TargetKind release -Target '1.18.9/../1.19.0' -LockId $id -CacheRoot $cache -LockDirectory $catalog } 'exact MapTool'
    Assert-DependencyRejection { Resolve-MapToolDependencies -TargetKind release -Target '1.19.0' -LockId $id -CacheRoot $cache -LockDirectory $catalog } 'does not match'
    Assert-DependencyRejection { Resolve-MapToolDependencies -TargetKind development -Target ('a'*12) -LockId $id -CacheRoot $cache -LockDirectory $catalog } 'exact MapTool'
    Assert-DependencyRejection { Resolve-MapToolDependencies -TargetKind release -Target '1.18.9' -LockId ('0'*64) -CacheRoot $cache -LockDirectory $catalog } 'does not exist'
    $sourceRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
    Assert-DependencyRejection { Resolve-MapToolDependencies -TargetKind release -Target '1.18.9' -LockId $id -CacheRoot $sourceRoot -LockDirectory $catalog } 'outside source repositories'
    $development = 'b'*40
    if ((Get-MapToolTargetPath development $development) -cne "development/$development") { throw 'Incorrect development layout' }
    $lock.target.kind = 'development'; $lock.target.version = $development; $lock.target.upstreamRevision = $development
    $developmentId = Get-MapToolDependencyLockId $lock
    if ($developmentId -ceq $id) { throw 'Development combination reused release identity' }
    $lock.lockId = $developmentId
    Write-DependencyTestLock $lock $catalog $developmentId
    $developmentRoot = (New-Item -ItemType Directory -Path (Join-Path $cache "maptool/development/$development") -Force).FullName
    Copy-Item -LiteralPath (Join-Path $base 'assets') -Destination $developmentRoot -Recurse
    $developmentDeps = (New-Item -ItemType Directory -Path (Join-Path $developmentRoot "dependencies/$developmentId") -Force).FullName
    Copy-Item -LiteralPath $companions -Destination $developmentDeps -Recurse
    $null = Resolve-MapToolDependencies -TargetKind development -Target $development -LockId $developmentId -CacheRoot $cache -LockDirectory $catalog
    $lock.target.kind = 'release'; $lock.target.version = '1.18.9'; $lock.target.upstreamRevision = 'a'*40; $lock.lockId = $id

    $jar = Join-Path $companions 'b.jar'
    Remove-Item -LiteralPath $jar
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'Missing dependency'
    Copy-Item -LiteralPath (Join-Path $inputs 'z.jar') -Destination $jar
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'Dependency identity mismatch'
    Copy-Item -LiteralPath (Join-Path $inputs 'b.jar') -Destination $jar -Force
    $alias = Join-Path $companions 'legacy.jar'
    Copy-Item -LiteralPath $jar -Destination $alias
    Assert-DependencyRejection { Assert-MapToolLockedJar (Get-Item (Join-Path $companions 'z.jar')) $lock.companions[0] } 'Unexpected manifest-relative dependency'
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'Unexpected dependency entry'
    Remove-Item -LiteralPath $alias

    $first = $lock.companions[0]; $second = $lock.companions[1]
    $lock.companions = @($second,$first)
    Write-DependencyTestLock $lock $catalog $id
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'Incorrect companion order'
    $second.ordinal = 1; $first.ordinal = 2
    Write-DependencyTestLock $lock $catalog $id
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'lock identity mismatch'
    $second.name = 'Z.jar'
    Write-DependencyTestLock $lock $catalog $id
    Assert-DependencyRejection { Resolve-MapToolDependencies @argsForLock } 'Duplicate dependency filename'
    Write-Host 'PASS synthetic dependency selection, identity, inventory, ordering, substitution and manifest alias checks'

    $lock.companions = @()
    $emptyId = Get-MapToolDependencyLockId $lock
    if ($emptyId -ceq $id) { throw 'Empty and full inventories share a lock identity' }
    $lock.lockId = $emptyId
    Write-DependencyTestLock $lock $catalog $emptyId
    $emptyRoot = (New-Item -ItemType Directory -Path (Join-Path $base "dependencies/$emptyId/companions") -Force).FullName
    $emptyArgs = @{TargetKind='release';Target='1.18.9';LockId=$emptyId;CacheRoot=$cache;LockDirectory=$catalog}
    $minimal = Resolve-MapToolDependencies @emptyArgs
    if ($minimal.Companions.Count -ne 0 -or $minimal.ClassPath -cne $resolved.StandaloneJar) {
        throw 'Empty inventory must resolve only the standalone JAR'
    }
    foreach ($bad in @($null, '', [pscustomobject]@{})) {
        $lock.companions = $bad
        Write-DependencyTestLock $lock $catalog $emptyId
        Assert-DependencyRejection { Resolve-MapToolDependencies @emptyArgs } 'explicit companion inventory array'
    }
    $lock.PSObject.Properties.Remove('companions')
    Write-DependencyTestLock $lock $catalog $emptyId
    Assert-DependencyRejection { Resolve-MapToolDependencies @emptyArgs } 'explicit companion inventory array'
    $lock | Add-Member -NotePropertyName companions -NotePropertyValue @()
    Write-DependencyTestLock $lock $catalog $emptyId
    Copy-Item -LiteralPath (Join-Path $inputs 'b.jar') -Destination $emptyRoot
    Assert-DependencyRejection { Resolve-MapToolDependencies @emptyArgs } 'Unexpected dependency entry'
    Remove-Item -LiteralPath (Join-Path $emptyRoot 'b.jar')
    Copy-Item -LiteralPath (Join-Path $inputs 'z.jar') -Destination $resolved.StandaloneJar -Force
    Assert-DependencyRejection { Resolve-MapToolDependencies @emptyArgs } 'Dependency identity mismatch'
    $attribute = (Get-Command Resolve-MapToolDependencies).Parameters['LockId'].Attributes |
        Where-Object { $_ -is [Management.Automation.ParameterAttribute] }
    if (!$attribute.Mandatory) { throw 'Version-only selection must require an explicit lock ID' }
    Write-Host 'PASS explicit empty inventory, invalid inventories, standalone hash and exact lock selection'

    if ($VerifyStage5ABaseline) {
        $repo = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
        $accepted = Join-Path $repo 'artifacts/native-headless/production-3f7d1b175d3a41769350ea5bb8d5eb5f/production.json'
        $app = 'C:\Program Files\Maptool 1.18.9\app'
        $baselineId = '9A5FB5AE7D73965A0F20A208C215790260D42C03BF7089F100DC24D0D23E0314'
        $baseline = Get-Content -LiteralPath (Join-Path $PSScriptRoot "locks/$baselineId.json") -Raw | ConvertFrom-Json
        if ((Get-FileHash -LiteralPath $accepted).Hash -cne '7AD6F7A5A10E2A785FE4722FD49A45400A63B102F44A9851627EBAE23E026EFC') {
            throw 'Unexpected Stage 5A manifest identity'
        }
        $manifest = Get-Content -LiteralPath $accepted -Raw | ConvertFrom-Json
        if ($baseline.target.version -cne $manifest.mapToolVersion -or
            $baseline.target.upstreamRevision -cne $manifest.upstreamRevision -or
            $baseline.standalone.sha256 -cne $manifest.mapToolJarSha256 -or
            $baseline.companions.Count -ne 297 -or $manifest.companions.Count -ne 297) { throw 'Stage 5A identity mismatch' }
        $baselineAsset = (New-Item -ItemType Directory -Force -Path (Join-Path $base "assets/$($baseline.standalone.sha256)")).FullName
        $baselineCompanions = (New-Item -ItemType Directory -Force -Path (Join-Path $base "dependencies/$baselineId/companions")).FullName
        Copy-Item -LiteralPath (Join-Path $repo $baseline.standalone.name) -Destination $baselineAsset
        for ($i = 0; $i -lt 297; $i++) {
            $entry = $baseline.companions[$i]
            if ($entry.name -cne $manifest.companions[$i].name -or $entry.sha256 -cne $manifest.companions[$i].sha256) {
                throw "Stage 5A companion mismatch at ordinal $($i+1)"
            }
            Copy-Item -LiteralPath (Join-Path $app $entry.name) -Destination $baselineCompanions
        }
        $result = Resolve-MapToolDependencies -TargetKind release -Target '1.18.9' -LockId $baselineId -CacheRoot $cache
        if ($result.Companions.Count -ne 297) { throw 'Unexpected baseline classpath size' }
        Write-Host 'PASS accepted Stage 5A standalone JAR and 297 ordered companions in a disposable external cache'
        $standaloneId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
        $null = New-Item -ItemType Directory -Force -Path (Join-Path $base "dependencies/$standaloneId/companions")
        $standaloneOnly = Resolve-MapToolDependencies -TargetKind release -Target '1.18.9' -LockId $standaloneId -CacheRoot $cache
        if ($standaloneOnly.Companions.Count -ne 0 -or $standaloneOnly.ClassPath -cne $result.StandaloneJar) {
            throw 'The two accepted locks must resolve separately and share the verified standalone asset'
        }
        Write-Host 'PASS both accepted MapTool 1.18.9 locks coexist with the same standalone asset'
    }
} finally {
    Remove-IsolatedCampaignStage $stage.Root $stage.Parent
}
