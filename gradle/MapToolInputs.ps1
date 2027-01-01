# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [Parameter(Mandatory)] [string] $Version,
    [Parameter(Mandatory)] [string] $Profile,
    [Parameter(Mandatory)] [string] $LockDirectory,
    [Parameter(Mandatory)] [string] $CacheRoot,
    [Parameter(Mandatory)] [string] $Source
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$module = Join-Path $repo 'src/MapTool.Headless.Java'
. (Join-Path $module 'distribution/MapToolDependencies.ps1')
$selection = Get-Content -Raw -LiteralPath $Profile | ConvertFrom-Json
$runtime = Resolve-MapToolDependencies -TargetKind release -Target $Version -LockId $selection.lockId `
    -CacheRoot $CacheRoot -LockDirectory $LockDirectory
Write-Host "Verified MapTool $Version, lock $($runtime.LockId), $($runtime.Companions.Count) companions"

# Only the patch inputs are read, including when using a GitHub source ZIP.
. (Join-Path $module 'PathPreviewBuild.ps1')
$patch = Join-Path $module 'native-stage-one.patch'
$walker = Join-Path $module 'src/isolatedPathfinding/walker.patch'
$work = "build/tmp/prepareOverlay/$([Guid]::NewGuid().ToString('N'))"
$stage = Join-Path $repo $work
$java = Join-Path $stage 'java'
$original = Join-Path $stage 'original'
$utf8 = [Text.UTF8Encoding]::new($false, $true)
$archive = $null
$hash = [Security.Cryptography.IncrementalHash]::CreateHash('SHA256')
try {
    if (Test-Path -LiteralPath $Source -PathType Leaf) {
        $archive = [IO.Compression.ZipFile]::OpenRead($Source)
        $roots = @($archive.Entries | Where-Object FullName -Match '^([^/]+/)?src/main/java/net/rptools/maptool/client/MapTool\.java$')
        if ($roots.Count -ne 1) { throw 'Expected a single MapTool source root' }
        $prefix = $roots[0].FullName -replace 'net/rptools/maptool/client/MapTool\.java$', ''
    }
    foreach ($diff in $patch, $walker) {
        foreach ($line in Get-Content -LiteralPath $diff) {
            if (!$line.StartsWith('--- a/')) { continue }
            $name = $line.Substring(6)
            $packedFile = $diff -eq $patch -and $name -ceq 'net/rptools/lib/io/PackedFile.java'
            if (!$packedFile -and $name -cnotmatch '^net/rptools/maptool/([a-zA-Z0-9_]+/)*[a-zA-Z0-9_]+\.java$') {
                throw "Unexpected upstream path: $name"
            }
            if ($archive) {
                $entry = $archive.GetEntry($prefix + $name)
                if (!$entry -or $entry.Length -gt 4MB) { throw "Missing or oversized source: $name" }
                $reader = [IO.StreamReader]::new($entry.Open(), $utf8)
                try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
            } else {
                $text = [IO.File]::ReadAllText((Join-Path $Source "src/main/java/$name"), $utf8)
            }
            $bytes = $utf8.GetBytes($text.Replace("`r`n", "`n"))
            if ($diff -eq $patch) {
                $hash.AppendData($bytes)
                $target = Join-Path $java $name
            } else {
                $target = Join-Path $original $name
            }
            [void][IO.Directory]::CreateDirectory((Split-Path -Parent $target))
            [IO.File]::WriteAllBytes($target, $bytes)
        }
    }
    if ([BitConverter]::ToString($hash.GetHashAndReset()).Replace('-', '') -cne $selection.overlaySha256) {
        throw 'Normalized upstream source does not match the selected overlay profile'
    }
} finally {
    $hash.Dispose()
    if ($archive) { $archive.Dispose() }
}

& git -C $repo apply --no-index "--directory=$work/java" $patch
if ($LASTEXITCODE) { throw 'Native overlay failed to apply' }
& git -C $repo apply --no-index --reverse --check "--directory=$work/java" $patch
if ($LASTEXITCODE) { throw 'Native overlay reverse check failed' }

# Preserve the original 1.18.9 patch for historical builds. Change only its
# version assignment in the generated copy for an explicitly selected lock.
$facade = Join-Path $java 'net/rptools/maptool/client/MapTool.java'
$text = [IO.File]::ReadAllText($facade, $utf8)
$marker = '    version = "1.18.9";'
if ([regex]::Matches($text, [regex]::Escape($marker)).Count -ne 1) {
    throw 'Expected one Headless version assignment'
}
[IO.File]::WriteAllText($facade, $text.Replace($marker, ('    version = "' + $Version + '";')), $utf8)
$preview = New-PathPreviewSources $repo $work $original
$generated = Join-Path $repo 'build/generated/maptool'
# Gradle owns this output. Publish only the patched and renamed sources.
[void][IO.Directory]::CreateDirectory($generated)
Copy-Item -LiteralPath $java -Destination (Join-Path $generated 'overlay') -Recurse
Copy-Item -LiteralPath $preview -Destination (Join-Path $generated 'preview') -Recurse
