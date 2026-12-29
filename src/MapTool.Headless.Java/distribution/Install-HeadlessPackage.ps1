# SPDX-License-Identifier: AGPL-3.0-or-later
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $InstallationRoot,
    [Parameter(Mandatory)] [string] $Version,
    [Parameter(Mandatory)] [string] $PackageSha256,
    [Parameter(Mandatory)] [string] $LockId,
    [ValidateNotNullOrEmpty()] [string] $PackageDirectory
)
$ErrorActionPreference = 'Stop'
# Invoke this script with &, so the resolver's strict mode stays in script scope.
. (Join-Path $PSScriptRoot 'MapToolDependencies.ps1')
. (Join-Path $PSScriptRoot 'StandaloneAcquisition.ps1')

if ($Version -cne '0.1.0-dev.1' -or
    $PackageSha256 -cne 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072' -or
    $LockId -cne '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F') {
    throw 'Select the exact admitted Headless version, package digest and standalone lock.'
}
$manifestHash = 'C656C1E068CEE44EEA1DD8EAF302C5BD53D1D39E1564915D073147425F0E0864'
$mapToolVersion = '1.18.9'
$jarName = 'headless-production.jar'
$releasePath = "headless/$Version/$PackageSha256"
$lockName = "$LockId.json"
$indexName = 'compatibility-index.json'
$inventory = @($jarName, 'package.json', $lockName, $indexName)

function Read-VerifiedHeadlessPackage([string] $Directory) {
    $null = Get-MapToolPlainItem $Directory $true
    $manifest = Get-MapToolPlainItem (Join-Path $Directory 'package.json') $false
    $jar = Get-MapToolPlainItem (Join-Path $Directory $jarName) $false
    if ((Get-FileHash -LiteralPath $manifest.FullName -Algorithm SHA256).Hash -cne $manifestHash -or
        (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash -cne $PackageSha256) {
        throw 'Headless package or package metadata digest mismatch.'
    }
    Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json
}

function New-HeadlessCompatibilityIndex {
    $ipc = 'native-adapter-json-lines-v1'
    $identity = @('headless-compatibility-v1', $Version, $PackageSha256, 'release', $mapToolVersion,
        $LockId, $ipc, 'Windows', 'x64', '21') -join [char]10
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $id = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($identity))).Replace('-', '')
    } finally { $sha.Dispose() }
    [ordered]@{
        schemaVersion = 1
        combinations = @([ordered]@{
            id = $id
            release = [ordered]@{ id = $PackageSha256; path = "$releasePath/package.json" }
            dependencies = [ordered]@{ id = $LockId; path = "$releasePath/$lockName" }
            maptoolTarget = [ordered]@{ kind = 'release'; version = $mapToolVersion }
            environment = [ordered]@{ os = 'Windows'; architecture = 'x64'; javaMajor = 21 }
            ipcContract = $ipc
            status = 'partially-validated'
            capabilities = [ordered]@{
                socketFreeIpc = [ordered]@{
                    status = 'validated'
                    scope = 'Packaged synthetic campaign readiness, NPC list and details, class and resource origins, and shutdown.'
                    evidence = @([ordered]@{ kind = 'automated'; ref = 'Stage 5D.3b.1 packaged socket-free smoke' })
                }
                connectedLifecycle = [ordered]@{ status = 'untested'; scope = 'Packaged connected lifecycle.'; evidence = @() }
                macroExecution = [ordered]@{ status = 'untested'; scope = 'Packaged native macro execution.'; evidence = @() }
            }
            limitations = @(
                'Reference validation used Eclipse Adoptium Temurin 21.0.13.1+2-LTS on Windows x64.',
                'Other compatible Java 21 distributions are permitted and require separate qualification.'
            )
        })
    }
}

function Resolve-HeadlessStandalone($Manifest, [string] $LockDirectory) {
    $dependency = Resolve-MapToolDependencies -TargetKind release -Target $mapToolVersion -LockId $LockId -CacheRoot $root -LockDirectory $LockDirectory
    $expected = Join-Path $root "maptool/$mapToolVersion/assets/$($Manifest.maptool.sha256)/$($Manifest.maptool.standalone)"
    if ($dependency.Companions.Count -ne 0 -or
        $dependency.StandaloneJar -ine [IO.Path]::GetFullPath($expected)) {
        throw 'Installed dependency inventory does not match the Headless package.'
    }
    $dependency
}

function Read-HeadlessInstallation([string] $Directory, [string] $Outcome) {
    $null = Get-MapToolPlainItem $Directory $true
    Assert-MapToolDirectoryInventory $Directory $inventory
    $manifest = Read-VerifiedHeadlessPackage $Directory
    $indexFile = Get-MapToolPlainItem (Join-Path $Directory $indexName) $false
    $index = Get-Content -LiteralPath $indexFile.FullName -Raw | ConvertFrom-Json
    # Validate the complete admitted record, including its relative references.
    if (($index | ConvertTo-Json -Depth 15 -Compress) -cne
        ((New-HeadlessCompatibilityIndex) | ConvertTo-Json -Depth 15 -Compress)) {
        throw 'Compatibility index does not match the admitted combination.'
    }
    $dependency = Resolve-HeadlessStandalone $manifest $Directory
    [pscustomobject]@{
        Outcome = $Outcome
        Version = $Version
        PackageSha256 = $PackageSha256
        ClassTreeSha256 = $manifest.productionClassTreeSha256
        PackageDirectory = $Directory
        IndexPath = $indexFile.FullName
        CombinationId = $index.combinations[0].id
        LockId = $LockId
        StandaloneJar = $dependency.StandaloneJar
        StandaloneSha256 = $manifest.maptool.sha256
        CompanionCount = $dependency.Companions.Count
        ClassPath = (Join-Path $Directory $jarName) + ';' + $dependency.ClassPath
    }
}

$root = (Get-MapToolPlainItem $InstallationRoot $true).FullName
$headless = Join-Path $root 'headless'
$versionRoot = Join-Path $headless $Version
$destination = Join-Path $versionRoot $PackageSha256
$promote = $PSBoundParameters.ContainsKey('PackageDirectory')
if ($promote) {
    $manifest = Read-VerifiedHeadlessPackage $PackageDirectory
    $catalog = Join-Path $PSScriptRoot 'locks'
    $null = Resolve-HeadlessStandalone $manifest $catalog
    $versionRoot = Initialize-MapToolCacheDirectory $versionRoot
}
$null = Get-MapToolPlainItem $headless $true
$null = Get-MapToolPlainItem $versionRoot $true
if (!$promote) { return Read-HeadlessInstallation $destination 'resolved' }
if (Test-Path -LiteralPath $destination) { return Read-HeadlessInstallation $destination 'reused' }

$stage = Join-Path $versionRoot ('.promote-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $stage
try {
    foreach ($name in @($jarName, 'package.json')) {
        Copy-Item -LiteralPath (Join-Path $PackageDirectory $name) -Destination (Join-Path $stage $name)
    }
    Copy-Item -LiteralPath (Join-Path $catalog $lockName) -Destination (Join-Path $stage $lockName)
    $json = (New-HeadlessCompatibilityIndex) | ConvertTo-Json -Depth 15
    [IO.File]::WriteAllText((Join-Path $stage $indexName), $json, [Text.UTF8Encoding]::new($false))
    $verified = Read-HeadlessInstallation $stage 'staged'
    try { [IO.Directory]::Move($stage, $destination) }
    catch [IO.IOException] {
        if (!(Test-Path -LiteralPath $destination)) { throw }
        return Read-HeadlessInstallation $destination 'concurrent-reuse'
    }
    $verified.Outcome = 'promoted'
    $verified.PackageDirectory = $destination
    $verified.IndexPath = Join-Path $destination $indexName
    $verified.ClassPath = (Join-Path $destination $jarName) + ';' + $verified.StandaloneJar
    $verified
} finally {
    if (Test-Path -LiteralPath $stage) {
        $owned = Get-MapToolPlainItem $stage $true
        if ($owned.FullName -cne $stage -or $owned.Parent.FullName -cne $versionRoot) { throw 'Unexpected promotion stage path.' }
        foreach ($name in $inventory) {
            $file = Join-Path $stage $name
            if (Test-Path -LiteralPath $file) {
                $null = Get-MapToolPlainItem $file $false
                [IO.File]::Delete($file)
            }
        }
        [IO.Directory]::Delete($stage)
    }
}
