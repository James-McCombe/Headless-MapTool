# SPDX-License-Identifier: AGPL-3.0-or-later

function Initialize-MapToolCacheDirectory([string] $Path) {
    $absolute = [IO.Path]::GetFullPath($Path)
    if ($absolute.TrimEnd('\', '/') -eq [IO.Path]::GetPathRoot($absolute).TrimEnd('\', '/')) {
        throw 'A filesystem root cannot be a runtime cache.'
    }
    for ($candidate = [IO.DirectoryInfo]::new($absolute); $candidate; $candidate = $candidate.Parent) {
        if (Test-Path -LiteralPath $candidate.FullName -ErrorAction Stop) {
            $null = Get-MapToolPlainItem $candidate.FullName $true
            if (Test-Path -LiteralPath (Join-Path $candidate.FullName '.git') -ErrorAction Stop) {
                throw 'The runtime cache must be outside source repositories.'
            }
        }
    }
    $null = [IO.Directory]::CreateDirectory($absolute)
    return (Get-MapToolPlainItem $absolute $true).FullName
}

function Get-VerifiedStandaloneCacheAsset([string] $Directory, $Entry) {
    Assert-MapToolDirectoryInventory $Directory @($Entry.name)
    $asset = Get-MapToolPlainItem (Join-Path $Directory $Entry.name) $false
    Assert-MapToolLockedJar $asset $Entry
    return $asset.FullName
}

function Install-VerifiedStandaloneCacheAsset([string] $AssetsDirectory, $Entry, [scriptblock] $Receive) {
    $assets = (Get-MapToolPlainItem $AssetsDirectory $true).FullName
    Assert-MapToolJarName $Entry.name
    if ($Entry.sha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'Invalid standalone asset SHA-256.' }
    $destination = Join-Path $assets $Entry.sha256
    if (Test-Path -LiteralPath $destination -ErrorAction Stop) {
        return [pscustomobject]@{ Outcome = 'reused'; Path = Get-VerifiedStandaloneCacheAsset $destination $Entry }
    }

    # Stage beside the destination so directory promotion is on one volume.
    $stage = Join-Path $assets ('.acquire-' + [Guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $stage -ErrorAction Stop
    $file = Join-Path $stage $Entry.name
    try {
        try { $null = & $Receive $file }
        catch { throw 'Standalone acquisition failed before verification. No asset was promoted.' }
        $null = Get-VerifiedStandaloneCacheAsset $stage $Entry
        try { [IO.Directory]::Move($stage, $destination) }
        catch [IO.IOException] {
            # A concurrent process may have published first. Trust only a verified winner.
            if (!(Test-Path -LiteralPath $destination -ErrorAction Stop)) { throw 'Standalone cache promotion failed.' }
            return [pscustomobject]@{ Outcome = 'concurrent-reuse'; Path = Get-VerifiedStandaloneCacheAsset $destination $Entry }
        }
        return [pscustomobject]@{ Outcome = 'acquired'; Path = Get-VerifiedStandaloneCacheAsset $destination $Entry }
    } finally {
        if (Test-Path -LiteralPath $stage -ErrorAction Stop) {
            $owned = Get-MapToolPlainItem $stage $true
            if ($owned.FullName -cne $stage -or $owned.Parent.FullName -cne $assets) { throw 'Unexpected acquisition stage path.' }
            if (Test-Path -LiteralPath $file -ErrorAction Stop) {
                $null = Get-MapToolPlainItem $file $false
                [IO.File]::Delete($file)
            }
            # Nonrecursive: preserve and report any unexpected stage contents.
            [IO.Directory]::Delete($stage)
        }
    }
}
