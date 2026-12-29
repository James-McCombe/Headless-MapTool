# SPDX-License-Identifier: AGPL-3.0-or-later
Set-StrictMode -Version Latest

function Assert-MapToolJarName([string] $Name) {
    if ($Name -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*\.jar$' -or
        $Name -match '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])\.') {
        throw "Invalid JAR filename: $Name"
    }
}

function Get-MapToolTargetPath([string] $TargetKind, [string] $Target) {
    if ($TargetKind -ceq 'release' -and $Target -cmatch '^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') {
        return $Target
    }
    if ($TargetKind -ceq 'development' -and $Target -cmatch '^[0-9a-f]{40}$') {
        return "development/$Target"
    }
    throw 'Select an exact MapTool release version or full lowercase development commit.'
}

function Get-MapToolDependencyLockId($Lock) {
    if ($Lock.schemaVersion -isnot [int] -or $Lock.schemaVersion -ne 1) {
        throw 'Unsupported dependency lock schema.'
    }
    $null = Get-MapToolTargetPath $Lock.target.kind $Lock.target.version
    if ($Lock.target.upstreamRevision -cnotmatch '^[0-9a-f]{40}$' -or
        ($Lock.target.kind -ceq 'development' -and $Lock.target.version -cne $Lock.target.upstreamRevision)) {
        throw 'Invalid upstream revision in dependency lock.'
    }
    if ($Lock.requirements.javaMajor -isnot [int] -or $Lock.requirements.javaMajor -ne 21) {
        throw 'Unsupported Java requirement in dependency lock.'
    }
    $records = [Collections.Generic.List[string]]::new()
    $records.Add('headless-maptool-dependency-lock-v1')
    $records.Add("target $($Lock.target.kind) $($Lock.target.version) $($Lock.target.upstreamRevision)")
    $records.Add("java $($Lock.requirements.javaMajor)")
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    if (!$Lock.PSObject.Properties['companions'] -or $Lock.companions -isnot [array]) {
        throw 'An explicit companion inventory array is required.'
    }
    $ordinal = 0
    foreach ($jar in (@($Lock.standalone) + $Lock.companions)) {
        Assert-MapToolJarName $jar.name
        if (!$seen.Add($jar.name)) { throw "Duplicate dependency filename: $($jar.name)" }
        if ($jar.sha256 -cnotmatch '^[A-F0-9]{64}$') { throw "Invalid SHA-256 for $($jar.name)" }
        if ($ordinal -gt 0 -and ($jar.ordinal -isnot [int] -or $jar.ordinal -ne $ordinal)) {
            throw "Incorrect companion order at ordinal $ordinal."
        }
        if ($jar.manifestClassPath -isnot [array]) { throw "Invalid manifest Class-Path inventory for $($jar.name)" }
        $records.Add("jar $ordinal $($jar.name) $($jar.sha256)")
        foreach ($reference in $jar.manifestClassPath) {
            Assert-MapToolJarName $reference.name
            if ($reference.expected -cnotin @('absent', 'locked-companion')) { throw 'Invalid manifest-relative resolution policy.' }
            if ($reference.expected -ceq 'locked-companion' -and
                ($ordinal -eq 0 -or $reference.name -cnotin @($Lock.companions | ForEach-Object name))) {
                throw 'Expected manifest-relative companion is outside its locked directory inventory.'
            }
            $records.Add("$($reference.expected) $($reference.name)")
        }
        $ordinal++
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $digest = $sha.ComputeHash([Text.Encoding]::UTF8.GetBytes(($records -join [char]10)))
        return [BitConverter]::ToString($digest).Replace('-', '')
    } finally { $sha.Dispose() }
}

function Get-MapToolPlainItem([string] $Path, [bool] $Directory) {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    if ($item.PSProvider.Name -ne 'FileSystem' -or $Directory -ne [bool]$item.PSIsContainer -or
        ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $item.FullName -match ';') {
        throw "Invalid dependency path: $Path"
    }
    return $item
}

function Get-MapToolManifestClassPath([string] $Jar) {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop
    $archive = [IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        $manifests = @($archive.Entries | Where-Object FullName -IEQ 'META-INF/MANIFEST.MF')
        if ($manifests.Count -gt 1) { throw "Ambiguous JAR manifest: $Jar" }
        if (!$manifests.Count) { return }
        if ($manifests[0].Length -gt 1MB) { throw "JAR manifest too large: $Jar" }
        $reader = [IO.StreamReader]::new($manifests[0].Open())
        try { $manifest = $reader.ReadToEnd() } finally { $reader.Dispose() }
        $main = ($manifest -split '\r\n\r\n|\n\n|\r\r', 2)[0] -replace '(?:\r\n|\n|\r) ', ''
        $headings = @($main -split '\r\n|\n|\r' | Where-Object { $_ -match '^Class-Path:' })
        if ($headings.Count -gt 1) { throw "Duplicate Class-Path headers: $Jar" }
        if ($headings.Count) {
            if ($headings[0] -notmatch '^Class-Path: (.*)$') { throw "Invalid Class-Path header: $Jar" }
            $value = $Matches[1]
            if ($value.Trim()) { $value.Trim() -split '\s+' }
        }
    } finally { $archive.Dispose() }
}

function Assert-MapToolLockedJar($File, $Entry) {
    if ($File.Name -cne $Entry.name -or (Get-FileHash -LiteralPath $File.FullName -Algorithm SHA256 -ErrorAction Stop).Hash -cne $Entry.sha256) {
        throw "Dependency identity mismatch: $($Entry.name)"
    }
    $actual = @(Get-MapToolManifestClassPath $File.FullName)
    if ($actual.Count -ne $Entry.manifestClassPath.Count) { throw "Unexpected manifest Class-Path: $($Entry.name)" }
    for ($i = 0; $i -lt $actual.Count; $i++) {
        Assert-MapToolJarName $actual[$i]
        if ($actual[$i] -cne $Entry.manifestClassPath[$i].name) { throw "Unexpected manifest Class-Path: $($Entry.name)" }
        # Resolve relative to the declaring JAR. A present target must already
        # be an exact, independently verified member of the same companion set.
        $alias = Join-Path $File.DirectoryName $actual[$i]
        $matches = @(Get-ChildItem -LiteralPath $File.DirectoryName -Force -ErrorAction Stop |
            Where-Object Name -IEQ $actual[$i])
        if ($Entry.manifestClassPath[$i].expected -ceq 'locked-companion') {
            $target = Get-MapToolPlainItem $alias $false
            if ($target.Name -cne $actual[$i]) { throw "Manifest-relative filename mismatch: $alias" }
        } elseif ($matches.Count -or (Test-Path -LiteralPath $alias -ErrorAction Stop)) {
            throw "Unexpected manifest-relative dependency: $alias"
        }
    }
}

function Assert-MapToolDirectoryInventory([string] $Directory, [string[]] $Expected) {
    $items = @(Get-ChildItem -LiteralPath (Get-MapToolPlainItem $Directory $true).FullName -Force -ErrorAction Stop)
    foreach ($item in $items) {
        if ($item.Name -cnotin $Expected -or $item.PSIsContainer) { throw "Unexpected dependency entry: $($item.FullName)" }
    }
    if ($items.Count -ne $Expected.Count) { throw "Missing dependency entries in $Directory" }
}

function Resolve-MapToolDependencies {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)] [ValidateSet('release','development')] [string] $TargetKind,
        [Parameter(Mandatory)] [string] $Target,
        [Parameter(Mandatory)] [ValidatePattern('^[A-F0-9]{64}$', Options = 'None')] [string] $LockId,
        [Parameter(Mandatory)] [string] $CacheRoot,
        [string] $LockDirectory = (Join-Path $PSScriptRoot 'locks')
    )
    $targetPath = Get-MapToolTargetPath $TargetKind $Target
    $lockFile = Get-MapToolPlainItem (Join-Path $LockDirectory "$LockId.json") $false
    $lock = Get-Content -LiteralPath $lockFile.FullName -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
    if ($lock.target.kind -cne $TargetKind -or $lock.target.version -cne $Target) {
        throw 'Dependency lock does not match the selected MapTool target.'
    }
    if ($lock.lockId -cne $LockId -or (Get-MapToolDependencyLockId $lock) -cne $LockId) {
        throw 'Dependency lock identity mismatch.'
    }

    $root = Get-MapToolPlainItem $CacheRoot $true
    for ($parent = $root; $parent; $parent = $parent.Parent) {
        $null = Get-MapToolPlainItem $parent.FullName $true
        if (Test-Path -LiteralPath (Join-Path $parent.FullName '.git') -ErrorAction Stop) {
            throw 'The runtime cache must be outside source repositories.'
        }
    }
    $targetRoot = $root.FullName
    foreach ($segment in (@('maptool') + $targetPath.Split('/'))) {
        $targetRoot = (Get-MapToolPlainItem (Join-Path $targetRoot $segment) $true).FullName
    }
    $assets = Get-MapToolPlainItem (Join-Path $targetRoot 'assets') $true
    $assetRoot = (Get-MapToolPlainItem (Join-Path $assets.FullName $lock.standalone.sha256) $true).FullName
    Assert-MapToolDirectoryInventory $assetRoot @($lock.standalone.name)
    $standalone = Get-MapToolPlainItem (Join-Path $assetRoot $lock.standalone.name) $false
    Assert-MapToolLockedJar $standalone $lock.standalone

    $dependencies = Get-MapToolPlainItem (Join-Path $targetRoot 'dependencies') $true
    $lockedRoot = Get-MapToolPlainItem (Join-Path $dependencies.FullName $LockId) $true
    $companionRoot = (Get-MapToolPlainItem (Join-Path $lockedRoot.FullName 'companions') $true).FullName
    Assert-MapToolDirectoryInventory $companionRoot @($lock.companions | ForEach-Object name)
    $ordered = foreach ($entry in $lock.companions) {
        $jar = Get-MapToolPlainItem (Join-Path $companionRoot $entry.name) $false
        Assert-MapToolLockedJar $jar $entry
        $jar.FullName
    }
    [pscustomobject]@{
        TargetKind = $TargetKind
        Target = $Target
        LockId = $LockId
        StandaloneJar = $standalone.FullName
        Companions = @($ordered)
        ClassPath = (@($standalone.FullName) + $ordered) -join ';'
    }
}
