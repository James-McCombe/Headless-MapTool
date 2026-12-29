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

# The trusted launcher tools admit reviewed tuples. Installed metadata alone
# cannot authorize a new package or enable a startup mode.
$admissions = @{
    '0.1.0-dev.1' = @{
        PackageSha256 = 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072'
        ManifestSha256 = 'C656C1E068CEE44EEA1DD8EAF302C5BD53D1D39E1564915D073147425F0E0864'
        LockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
        StartupModes = @('connected')
        LegacyIndex = $true
    }
    '0.1.0-dev.2' = @{
        PackageSha256 = '967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385'
        ManifestSha256 = '63CC3BF0DA675384CCB8AB480F784EA4400DF465F667E2BE47AF8F969CC68367'
        LockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
        StartupModes = @('connected', 'offline')
        LegacyIndex = $false
    }
    '0.1.0-dev.3' = @{
        PackageSha256 = '79E9B926752BF5FCB0F2CE5F18B13676DE93E700B7579705AD1BFF76029EBE44'
        ManifestSha256 = 'C937D5D3EE431DE53C0A31F64267036E232608C8010D5CD09AD9EF0FE0112E42'
        LockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
        StartupModes = @('connected', 'offline')
        ImplementedCapabilities = @('nativeDefaultCampaign', 'libraryPreparation', 'preparedLibraryInspection',
            'explicitLibraryActivation', 'initializationLifecycleReporting', 'nativeTeardown')
        LegacyIndex = $false
    }
}
$admission = $admissions[$Version]
if ($Version -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+-dev\.[1-9][0-9]*$' -or
    !$admission -or $PackageSha256 -cne $admission.PackageSha256 -or $LockId -cne $admission.LockId) {
    throw 'Select the exact admitted Headless version, package digest and standalone lock.'
}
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
    if ((Get-FileHash -LiteralPath $manifest.FullName -Algorithm SHA256).Hash -cne $admission.ManifestSha256 -or
        (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash -cne $PackageSha256) {
        throw 'Headless package or package metadata digest mismatch.'
    }
    $metadata = Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json
    if ($metadata.headlessVersion -cne $Version -or $metadata.headlessJar.name -cne $jarName -or
        $metadata.headlessJar.sha256 -cne $PackageSha256 -or $metadata.maptool.dependencyLockId -cne $LockId -or
        $metadata.maptool.version -cne $mapToolVersion -or $metadata.javaMajor -ne 21 -or
        (($metadata.classpathOrder -join ';') -cne "$jarName;$($metadata.maptool.standalone)")) {
        throw 'Headless package metadata does not bind the selected installation.'
    }
    $metadata
}

function New-HeadlessCapability([string] $Status, [string] $Scope, [string] $EvidenceRef) {
    [ordered]@{
        status = $Status
        scope = $Scope
        evidence = @(if ($EvidenceRef) { [ordered]@{ kind = 'automated'; ref = $EvidenceRef } })
    }
}

function New-HeadlessCompatibilityIndex {
    $ipc = 'native-adapter-json-lines-v1'
    $identity = @('headless-compatibility-v1', $Version, $PackageSha256, 'release', $mapToolVersion,
        $LockId, $ipc, 'Windows', 'x64', '21') -join [char]10
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $id = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($identity))).Replace('-', '')
    } finally { $sha.Dispose() }
    $index = [ordered]@{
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
    # Keep the original immutable index and its evidence verbatim. Only new
    # indexes carry explicit startup modes and the evidence for their own bytes.
    if ($admission.ContainsKey('ImplementedCapabilities')) {
        $entry = $index.combinations[0]
        $entry.startupModes = $admission.StartupModes
        $entry.implementedCapabilities = $admission.ImplementedCapabilities
        $entry.capabilities.Remove('socketFreeIpc')
        $entry.capabilities.archiveIntegrity = New-HeadlessCapability 'validated' `
            'Deterministic package and exact equivalence to the accepted development class tree.' `
            'Stage 5E.6a clean build and package verification'
        $entry.capabilities.developmentOfflineIpc = New-HeadlessCapability 'validated' `
            'Guarded native offline startup and preparation and inspection IPC in the equivalent development class tree.' `
            'Stage 5E.5e preparation IPC regression'
        $entry.capabilities.developmentActivationIpc = New-HeadlessCapability 'validated' `
            'Guarded approved activation and actual callback completion for the reviewed marker archive.' `
            'Stage 5E.5e activation IPC validation'
        $entry.capabilities.developmentTeardown = New-HeadlessCapability 'validated' `
            'Guarded native disposal with bounded cancellation and documented uncertain outcomes.' `
            'Stage 5E.5d guarded teardown'
        $entry.capabilities.installedOfflineStartup = New-HeadlessCapability 'untested' `
            'Native offline startup through the dev.3 installed launcher.'
        $entry.capabilities.installedLibraryLifecycle = New-HeadlessCapability 'untested' `
            'Preparation, activation, initialization reporting and teardown through the dev.3 installed launcher.'
        $entry.capabilities.macroExecution = New-HeadlessCapability 'unsupported' `
            'General-purpose native macro execution is outside this package contract.'
        $entry.limitations[0] = 'Reference development validation used Eclipse Adoptium Temurin 21.0.13.1+2-LTS on Windows x64.'
        $entry.limitations += 'Installed dev.3 runtime qualification is pending.'
    } elseif (!$admission.LegacyIndex) {
        $entry = $index.combinations[0]
        $entry.startupModes = $admission.StartupModes
        $entry.capabilities.Remove('socketFreeIpc')
        $entry.capabilities.archiveIntegrity = [ordered]@{
            status = 'validated'
            scope = 'Deterministic package and exact equivalence to the accepted development class tree.'
            evidence = @([ordered]@{ kind = 'automated'; ref = 'Stage 5E.3a clean build and package verification' })
        }
        $entry.capabilities.developmentOfflineIpc = [ordered]@{
            status = 'validated'
            scope = 'Guarded native default-campaign IPC in the equivalent development class tree.'
            evidence = @([ordered]@{ kind = 'automated'; ref = 'Stage 5E.2b guarded offline IPC' })
        }
        $entry.capabilities.developmentConnectedFixture = [ordered]@{
            status = 'validated'
            scope = 'Socket-free connected fixture in the equivalent development class tree.'
            evidence = @([ordered]@{ kind = 'automated'; ref = 'Stage 5E.2b connected-fixture regression' })
        }
        $entry.capabilities.installedOfflineStartup = [ordered]@{
            status = 'untested'
            scope = 'Native offline startup through the installed launcher.'
            evidence = @()
        }
        $entry.limitations[0] = 'Reference development validation used Eclipse Adoptium Temurin 21.0.13.1+2-LTS on Windows x64.'
    }
    $index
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
    $entry = $index.combinations[0]
    $startupModes = if ($entry.PSObject.Properties['startupModes']) { $entry.startupModes } else { 'connected' }
    $dependency = Resolve-HeadlessStandalone $manifest $Directory
    $resolved = [ordered]@{
        Outcome = $Outcome
        Version = $Version
        PackageSha256 = $PackageSha256
        ClassTreeSha256 = $manifest.productionClassTreeSha256
        PackageDirectory = $Directory
        IndexPath = $indexFile.FullName
        CombinationId = $entry.id
        StartupModes = @($startupModes)
        LockId = $LockId
        StandaloneJar = $dependency.StandaloneJar
        StandaloneSha256 = $manifest.maptool.sha256
        CompanionCount = $dependency.Companions.Count
        ClassPath = (Join-Path $Directory $jarName) + ';' + $dependency.ClassPath
    }
    if ($admission.ContainsKey('ImplementedCapabilities')) {
        $resolved.ImplementedCapabilities = @($entry.implementedCapabilities)
        $resolved.Capabilities = $entry.capabilities
        $resolved.ValidationStatus = $entry.status
    }
    [pscustomobject]$resolved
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
