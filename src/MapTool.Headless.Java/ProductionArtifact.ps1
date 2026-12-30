# SPDX-License-Identifier: AGPL-3.0-or-later

function Get-ProductionFileSetHash([string] $Root, [string[]] $Files) {
    $prefix = $Root.TrimEnd('\', '/') + '\'
    $records = foreach ($file in $Files) {
        $relative = $file.Substring($prefix.Length).Replace('\', '/')
        "$relative $((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash)"
    }
    [string[]] $ordered = @($records)
    [Array]::Sort($ordered, [StringComparer]::Ordinal)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes(($ordered -join "`n")))).Replace('-', '')
    } finally { $sha.Dispose() }
}

function Get-ProductionTreeHash([string] $Classes) {
    $files = @(Get-ChildItem -LiteralPath $Classes -Recurse -Force -File | ForEach-Object FullName)
    Get-ProductionFileSetHash $Classes $files
}

function Resolve-ProductionArtifact([string] $Artifact, [string] $MapToolJar, [string] $MapToolApp, [switch] $StandaloneOnly) {
    if ([string]::IsNullOrWhiteSpace($Artifact) -or !(Test-Path -LiteralPath $Artifact -PathType Container)) {
        throw 'Select a production artifact directory with -ProductionArtifact.'
    }
    $root = (Resolve-Path -LiteralPath $Artifact).Path
    $manifestPath = Join-Path $root 'production.json'
    if (!(Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        throw 'The selected directory lacks production.json. Select a BuildProduction artifact.'
    }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    $pinnedJar = '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9'
    $validDependencies = if ($StandaloneOnly) {
        $null -ne $manifest.companions -and $manifest.companions.Count -eq 0
    } else {
        $manifest.companions.Count -gt 0
    }
    if ($manifest.schema -ne 1 -or $manifest.artifact -cne (Split-Path -Leaf $root) -or
            $manifest.classes -cne 'classes' -or $manifest.mapToolVersion -cne '1.18.9' -or
            $manifest.mapToolJarSha256 -cne $pinnedJar -or !$validDependencies) {
        throw 'The selected production manifest has an invalid identity.'
    }
    $classes = Join-Path $root 'classes'
    if (!(Test-Path -LiteralPath (Join-Path $classes 'net/rptools/maptool/headless/NativeAdapter.class') -PathType Leaf) -or
            (Get-ProductionTreeHash $classes) -cne $manifest.classesSha256) {
        throw 'The selected production classes do not match their manifest.'
    }
    $jar = (Resolve-Path -LiteralPath $MapToolJar).Path
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -cne $pinnedJar) {
        throw 'The standalone MapTool JAR does not match the production manifest.'
    }
    if ($StandaloneOnly) {
        if (@($classes, $jar) -match ';') { throw 'Runtime classpath entries cannot contain semicolons.' }
        return [pscustomobject]@{ Root = $root; Manifest = $manifest; ClassPath = "$classes;$jar" }
    }
    $available = @{}
    Get-ChildItem -LiteralPath $MapToolApp -File -Filter '*.jar' | Where-Object Name -ne 'MapTool.jar' |
        ForEach-Object { $available.Add($_.Name, $_.FullName) }
    $dependencies = foreach ($dependency in $manifest.companions) {
        $path = $available[$dependency.name]
        if (!$path -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -cne $dependency.sha256) {
            throw "Companion JAR does not match the production manifest: $($dependency.name)"
        }
        $available.Remove($dependency.name)
        $path
    }
    if ($available.Count) { throw 'The companion directory contains JARs outside the production manifest.' }
    $entries = @($classes, $jar) + @($dependencies)
    if ($entries -match ';') { throw 'Runtime classpath entries cannot contain semicolons.' }
    [pscustomobject]@{ Root = $root; Manifest = $manifest; ClassPath = $entries -join ';' }
}

function New-NativeProductionLaunch([string] $JavaExe, [string] $ClassPath, [string] $DataDirectory) {
    $start = [Diagnostics.ProcessStartInfo]::new($JavaExe)
    $start.UseShellExecute = $false
    $start.Arguments = (@(
        '-Djava.awt.headless=true', '-Dmaptool.stageOne=true', '-Dmaptool.mcpObserver=true',
        '--add-opens=java.base/java.util=ALL-UNNAMED', '--add-opens=java.desktop/java.awt=ALL-UNNAMED',
        ('"-DMAPTOOL_DATADIR=' + $DataDirectory + '"'), ('"-DMAPTOOL_LOGDIR=' + (Join-Path $DataDirectory 'logs') + '"'),
        '-cp', ('"' + $ClassPath + '"'), 'net.rptools.maptool.headless.NativeAdapter'
    ) -join ' ')
    foreach ($name in @('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS')) {
        $start.EnvironmentVariables.Remove($name)
    }
    return $start
}
