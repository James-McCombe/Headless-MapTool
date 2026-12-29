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
$start = [Diagnostics.ProcessStartInfo]::new($java)
$start.UseShellExecute = $false
$start.Arguments = (@(
    '-Djava.awt.headless=true', '-Dmaptool.stageOne=true', '-Dmaptool.mcpObserver=true',
    '--add-opens=java.base/java.util=ALL-UNNAMED', '--add-opens=java.desktop/java.awt=ALL-UNNAMED',
    ('"-DMAPTOOL_DATADIR=' + $data + '"'), ('"-DMAPTOOL_LOGDIR=' + (Join-Path $data 'logs') + '"'),
    '-cp', ('"' + $runtime.ClassPath + '"'), 'net.rptools.maptool.headless.NativeAdapter'
) -join ' ')
foreach ($name in @('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS')) {
    $start.EnvironmentVariables.Remove($name)
}
$process = [Diagnostics.Process]::Start($start)
try {
    $process.WaitForExit()
    exit $process.ExitCode
} finally { $process.Dispose() }
