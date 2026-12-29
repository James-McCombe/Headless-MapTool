# SPDX-License-Identifier: AGPL-3.0-or-later
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Target,
    [Parameter(Mandatory)] [string] $LockId,
    [Parameter(Mandatory)] [ValidateNotNullOrEmpty()] [string] $CacheRoot
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'MapToolDependencies.ps1')
. (Join-Path $PSScriptRoot 'StandaloneAcquisition.ps1')

$approvedId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
if ($Target -cne '1.18.9' -or $LockId -cne $approvedId) {
    throw 'Acquisition currently supports only the approved standalone 1.18.9 lock.'
}
$lock = Get-Content -LiteralPath (Join-Path $PSScriptRoot "locks/$LockId.json") -Raw | ConvertFrom-Json
$url = 'https://github.com/RPTools/maptool/releases/download/1.18.9/MapTool-1.18.9.jar'
if ($lock.target.kind -cne 'release' -or $lock.target.version -cne $Target -or
    $lock.lockId -cne $LockId -or (Get-MapToolDependencyLockId $lock) -cne $LockId -or
    $lock.companions.Count -ne 0 -or $lock.acquisition.standalone.url -cne $url -or
    $lock.acquisition.standalone.sha256 -cne $lock.standalone.sha256) {
    throw 'Unexpected standalone acquisition identity.'
}
$root = Initialize-MapToolCacheDirectory $CacheRoot
$targetPath = 'maptool/' + (Get-MapToolTargetPath 'release' $Target)
$assets = Initialize-MapToolCacheDirectory (Join-Path $root "$targetPath/assets")
$companions = Initialize-MapToolCacheDirectory (Join-Path $root "$targetPath/dependencies/$LockId/companions")
Assert-MapToolDirectoryInventory $companions @()

$result = Install-VerifiedStandaloneCacheAsset $assets $lock.standalone {
    param([string] $Destination)
    $curl = Join-Path ([Environment]::GetFolderPath('System')) 'curl.exe'
    if (!(Test-Path -LiteralPath $curl -PathType Leaf)) { throw 'Windows curl.exe is required for acquisition.' }
    # Disable user curl configuration. Follow HTTPS redirects only and report
    # status codes without printing redirect URLs, headers or response bodies.
    $status = & $curl --disable --silent --fail --location --max-redirs 5 --proto '=https' --proto-redir '=https' --connect-timeout 20 --max-time 360 --max-filesize 320000000 --output $Destination --write-out '%{http_code}' -- $url
    $code = $LASTEXITCODE
    if ($code -ne 0 -or $status -cne '200') {
        if ($status -notmatch '^[0-9]{3}$') { $status = 'unavailable' }
        Write-Warning "Official standalone transfer failed (curl exit $code, HTTP $status)."
        throw 'Official standalone transfer failed.'
    }
}
$runtime = Resolve-MapToolDependencies -TargetKind release -Target $Target -LockId $LockId -CacheRoot $root
if ($runtime.Companions.Count -ne 0 -or $runtime.ClassPath -cne $result.Path) { throw 'Unexpected resolved cache inventory.' }
[pscustomobject]@{
    Outcome = $result.Outcome
    Target = $Target
    LockId = $LockId
    Source = $url
    SHA256 = $lock.standalone.sha256
    StandaloneJar = $runtime.StandaloneJar
    ClassPath = $runtime.ClassPath
    CompanionCount = $runtime.Companions.Count
}
