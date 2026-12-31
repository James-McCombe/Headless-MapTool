# Separate from the client overlay. No host classes enter a normal native build.
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [switch] $Rehearsal,
    [switch] $Mutation,
    [string] $ReviewedBuildRoot,
    [string] $ReviewedJar,
    [switch] $ReviewedGameplay,
    [string] $ProductionArtifact,
    [string] $SyntheticHostBuildRoot
)
$ErrorActionPreference = 'Stop'
$hostSource = Join-Path $PSScriptRoot 'src/isolatedHost'
$patch = Join-Path $hostSource 'host.patch'
$expected = 'E3C4E7602007C08EBDBBEB73CD11C7E451D5614E19616A618EDD96AE90DC7EE5'
if ($Rehearsal) {
    # Use the client adapter overlay in a separate output directory.
    $patch = Join-Path $PSScriptRoot 'native-stage-one.patch'
    $UpstreamSource = Join-Path $UpstreamSource 'src/main/java'
    $expected = '3589FA7429ED8C958180B5A109C05E410FF93D6C49566F9996DCB32C1BA1043E'
}
if ($ReviewedBuildRoot -or $ReviewedJar) {
    if (!$Rehearsal -or $Mutation -or !$ReviewedBuildRoot -or !$ReviewedJar) { throw 'Expected an isolated rehearsal build' }
    $repo = (Resolve-Path -LiteralPath $ReviewedBuildRoot).Path
    if ((Split-Path -Leaf $repo) -cnotmatch '^maptool-isolated-[0-9a-f]{32}$') { throw 'Expected an owned build directory' }
    $jar = (Resolve-Path -LiteralPath $ReviewedJar).Path
} else {
    $repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
    $jar = Join-Path $repo 'MapTool-1.18.9.jar'
}
$java = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).Path
$javac = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe')).Path
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne
        '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9') {
    throw 'Unexpected MapTool JAR'
}
$version = & $javac -version
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^javac 21(\.|$)') { throw 'Java 21 JDK required' }
if ($ReviewedGameplay -and !$ReviewedBuildRoot) { throw 'Reviewed gameplay requires an owned rehearsal stage' }
$production = $null
$deltaSource = Join-Path $PSScriptRoot 'src/main/java/net/rptools/maptool/headless/NativeTokenDeltas.java'
if ($PSBoundParameters.ContainsKey('ProductionArtifact')) {
    if (!$ReviewedBuildRoot -or !$Rehearsal -or $Mutation) {
        throw 'Production-backed test support requires an owned reviewed rehearsal stage.'
    }
    . (Join-Path $PSScriptRoot 'ProductionArtifact.ps1')
    $production = Resolve-ProductionArtifact $ProductionArtifact $jar $MapToolApp
    if ((Get-FileHash -LiteralPath $patch -Algorithm SHA256).Hash -cne $production.Manifest.nativePatchSha256 -or
            $expected -cne $production.Manifest.upstreamOverlaySha256) {
        throw 'The restricted overlay inputs do not match the selected production build.'
    }
    if ($ReviewedGameplay -and
            (!$production.Manifest.nativeTokenDeltasSourceSha256 -or
             (Get-FileHash -LiteralPath $deltaSource -Algorithm SHA256).Hash -cne $production.Manifest.nativeTokenDeltasSourceSha256)) {
        throw 'The selected artifact must record the matching NativeTokenDeltas source. Rebuild with BuildProduction.'
    }
}
if ($PSBoundParameters.ContainsKey('SyntheticHostBuildRoot')) {
    if (!$Mutation -or $Rehearsal -or $ReviewedBuildRoot -or $ReviewedJar -or $production) {
        throw 'SyntheticHostBuildRoot is only for a standalone synthetic host build.'
    }
    $stageRoot = Get-Item -LiteralPath $SyntheticHostBuildRoot -Force
    if (!$stageRoot.PSIsContainer -or $stageRoot.Name -cnotmatch '^maptool-isolated-[0-9a-f]{32}$' -or
        $stageRoot.Parent.FullName -ine (Get-Item -LiteralPath ([IO.Path]::GetTempPath())).FullName.TrimEnd('\', '/') -or
        @(Get-ChildItem -LiteralPath $stageRoot.FullName -Force).Count) {
        throw 'Expected an empty owned temporary host build directory.'
    }
    for ($directory = $stageRoot; $directory; $directory = $directory.Parent) {
        if ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'Synthetic host build directory contains a reparse point.'
        }
    }
    $repo = $stageRoot.FullName
}
$buildPath = if ($ReviewedBuildRoot -or $SyntheticHostBuildRoot) { 'build' } else { 'artifacts/isolated-host/' + [Guid]::NewGuid().ToString('N') }
$output = Join-Path $repo $buildPath
$sources = Join-Path $output 'upstream'
$classes = Join-Path $output 'classes'
New-Item -ItemType Directory -Path $sources, $classes | Out-Null
$hash = [Security.Cryptography.IncrementalHash]::CreateHash('SHA256')
try {
    foreach ($header in (Get-Content -LiteralPath $patch | Where-Object { $_.StartsWith('--- a/') })) {
        $relative = $header.Substring(6)
        if ($relative -cnotmatch '^((clientserver/)?src/main/java/)?net/rptools/(\w+/)+\w+\.java$') {
            throw 'Unexpected overlay path'
        }
        $target = Join-Path $sources $relative
        New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
        $content = [IO.File]::ReadAllText((Join-Path $UpstreamSource $relative)).Replace("`r`n", "`n")
        $bytes = [Text.Encoding]::UTF8.GetBytes($content)
        $hash.AppendData($bytes)
        [IO.File]::WriteAllBytes($target, $bytes)
    }
    if ([BitConverter]::ToString($hash.GetHashAndReset()).Replace('-', '') -ne $expected) {
        throw 'Overlay source does not match the pinned upstream revision'
    }
} finally { $hash.Dispose() }
$stagedOriginals = @()
Push-Location $repo
try {
    & git apply --no-index "--directory=$buildPath/upstream" $patch
    if ($LASTEXITCODE -ne 0) { throw 'Host overlay did not apply' }
    if ($Mutation) {
        # Only synthetic test outputs contain this one-writer registration grant or
        # advertise the fixed fixture. Never patch the checked-in execution guard.
        $extras = @('host/ordinary-advertisement.patch')
        if ($Rehearsal) {
            $extras = @('client/ordinary-execution.patch', 'client/combined-adapter.patch')
            foreach ($name in @('NativeExecution', 'NativeAdapter', 'NativeMutationIpc')) {
                $file = "net/rptools/maptool/headless/$name.java"
                $original = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "src/main/java/$file")).Path
                $stagedOriginals += $original
                $target = Join-Path $sources $file
                New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
                $content = [IO.File]::ReadAllText($original).Replace("`r`n", "`n")
                [IO.File]::WriteAllText($target, $content, [Text.UTF8Encoding]::new($false))
            }
        }
        foreach ($extra in $extras) {
            $syntheticPatch = Join-Path $PSScriptRoot "src/isolatedMutation/$extra"
            & git apply --no-index "--directory=$buildPath/upstream" $syntheticPatch
            if ($LASTEXITCODE -ne 0) { throw "Synthetic initialization overlay did not apply ($extra)" }
        }
    } else {
        if ($ReviewedGameplay) {
            # Hook only the staged test build. Leave the production and legacy delta paths intact.
            $original = $deltaSource
            $stagedOriginals += $original
            $target = Join-Path $sources 'NativeTokenDeltas.java'
            $body = [IO.File]::ReadAllText($original)
            $needle = 'public static void apply(Token token, Token.Update update, String name, Object value) {'
            if ($body.IndexOf($needle) -lt 0 -or $body.IndexOf($needle) -ne $body.LastIndexOf($needle)) {
                throw 'Unexpected native token delta entry point'
            }
            $body = $body.Replace($needle, $needle + "`n        if (OfflineGameplayScope.applyIfActive(token, update, name, value)) return;")
            [IO.File]::WriteAllText($target, $body, [Text.UTF8Encoding]::new($false))
        }
        # Only the campaign-based staged JVMs may use the reviewed pursuit resource order.
        $resourceDirectory = if ($Rehearsal) { "$buildPath/upstream" } else { "$buildPath/upstream/src/main/java" }
        & git apply --no-index "--directory=$resourceDirectory" (Join-Path $hostSource 'resource-order.patch')
        if ($LASTEXITCODE -ne 0) { throw 'Isolated resource-order overlay did not apply' }
    }
} finally { Pop-Location }
$standaloneJarIndex = 1
if ($production) {
    # Only the intended overrides precede the verified production classes.
    $classpath = "$classes;$($production.ClassPath)"
    $standaloneJarIndex = 2
} else {
    $deps = Get-ChildItem -LiteralPath $MapToolApp -File -Filter '*.jar' |
        Where-Object Name -ne 'MapTool.jar' | ForEach-Object FullName
    $classpath = (@($classes, $jar) + @($deps)) -join ';'
}
$roots = @($sources, (Join-Path $hostSource 'java'))
if ($Mutation) {
    # Compile the same host overlay against the synthetic entry point. Share
    # only isolation guards with the original campaign-based host.
    $roots = @($sources, (Join-Path $hostSource 'java/IsolatedNetworkGuard.java'),
        (Join-Path $hostSource 'java/IsolatedPreferencesFactory.java'))
    $side = if ($Rehearsal) { 'client' } else { 'host' }
    $roots += (Join-Path $PSScriptRoot 'src/isolatedMutation/common')
    $roots += (Join-Path $PSScriptRoot "src/isolatedMutation/$side")
}
if ($production) {
    $roots = @((Join-Path $sources 'net/rptools/maptool/model/library/addon/AddOnLibrary.java'))
    $roots += Get-Content -LiteralPath (Join-Path $PSScriptRoot 'ReviewedTestSources.txt') |
        Where-Object { $_ -and !$_.StartsWith('#') } | ForEach-Object { Join-Path $PSScriptRoot $_ }
    if ($ReviewedGameplay) { $roots += (Join-Path $sources 'NativeTokenDeltas.java') }
} elseif ($Rehearsal) {
    . (Join-Path $PSScriptRoot 'PathPreviewBuild.ps1')
    $roots += (New-PathPreviewSources $repo $buildPath $UpstreamSource)
    if (!$Mutation) { $roots += (Join-Path $PSScriptRoot 'src/isolatedRehearsal/java') }
    $roots += @('src/main/java','src/test/java',
        'src/isolatedPathfinding/java','src/isolatedPathfinding/test') |
        ForEach-Object { Join-Path $PSScriptRoot $_ }
}
$files = @(Get-ChildItem -LiteralPath $roots -Recurse -Filter '*.java' |
    Where-Object {
        (!$Rehearsal -or $_.Name -cne 'IsolatedHost.java') -and $_.FullName -notin $stagedOriginals -and
        (!$production -or $_.Name -notlike '*Tests.java')
    } | ForEach-Object FullName)
# The native classpath and full source paths together exceed Windows' command limit.
$sourceList = Join-Path $output 'sources.args'
$quoted = $files | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }
[IO.File]::WriteAllLines($sourceList, [string[]]$quoted, [Text.UTF8Encoding]::new($false))
& $javac '-proc:none' '-encoding' 'UTF-8' '-cp' $classpath '-d' $classes "@$sourceList"
if ($LASTEXITCODE -ne 0) { throw 'Isolated host compilation failed' }
if ($Rehearsal -and !$production) { Assert-NoStockWalkerClasses $classes }
if ($production) {
    $profileTarget = Join-Path $classes 'fixture-profiles'
    New-Item -ItemType Directory -Path $profileTarget | Out-Null
    Copy-Item -LiteralPath (Join-Path $hostSource 'fixture-profiles/pf2e-custom-v0-16-1.profile') -Destination $profileTarget
} elseif (!$Mutation) {
    Copy-Item -LiteralPath (Join-Path $hostSource 'fixture-profiles') -Destination $classes -Recurse
}
if ($production) {
    $productionClasses = Join-Path $production.Root 'classes'
    $overrides = @(Get-ChildItem -LiteralPath $classes -Recurse -File -Filter '*.class' | ForEach-Object {
        $relative = $_.FullName.Substring($classes.Length + 1).Replace('\', '/')
        if (Test-Path -LiteralPath (Join-Path $productionClasses $relative) -PathType Leaf) { $relative }
    } | Sort-Object)
    if ($overrides -notcontains 'net/rptools/maptool/model/library/addon/AddOnLibrary.class' -or
            ($ReviewedGameplay -and $overrides -notcontains 'net/rptools/maptool/headless/NativeTokenDeltas.class') -or
            ($overrides | Where-Object {
                $_ -cnotmatch '^net/rptools/maptool/model/library/addon/AddOnLibrary(\$[^/]+)?\.class$' -and
                (!$ReviewedGameplay -or $_ -cnotmatch '^net/rptools/maptool/headless/NativeTokenDeltas(\$[^/]+)?\.class$')
            })) {
        throw 'Unexpected production class overrides in restricted test support.'
    }
    $identity = [ordered]@{
        productionArtifact = $production.Manifest.artifact
        productionClassesSha256 = $production.Manifest.classesSha256
        restrictedOutputSha256 = Get-ProductionTreeHash $classes
        reviewedGameplay = [bool]$ReviewedGameplay
        compiler = $version
        overrides = $overrides
        sources = @($files | ForEach-Object {
            [ordered]@{ name = Split-Path -Leaf $_; sha256 = (Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash }
        })
    } | ConvertTo-Json -Depth 5 -Compress
    [IO.File]::WriteAllText((Join-Path $output 'test-support.json'), $identity, [Text.UTF8Encoding]::new($false))
    Write-Host "Restricted test-support identity: $identity"
}
[pscustomobject]@{ JavaExe = $java; ClassPath = $classpath; StandaloneJarIndex = $standaloneJarIndex; Production = $production }
