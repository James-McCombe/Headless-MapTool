# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [string] $ProductionArtifact,
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ProductionArtifact.ps1')

$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$runtime = Resolve-ProductionArtifact $ProductionArtifact (Join-Path $repo 'MapTool-1.18.9.jar') $MapToolApp
$java = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).Path
$data = Join-Path $runtime.Root ('session-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $data | Out-Null

# Inherit the process pipes. Stdout belongs to the native JSON-lines endpoint.
# NativeAdapter reads connection settings and the GM credential from its environment.
$start = New-NativeProductionLaunch $java $runtime.ClassPath $data
$process = [Diagnostics.Process]::Start($start)
try {
    $process.WaitForExit()
    exit $process.ExitCode
} finally { $process.Dispose() }
