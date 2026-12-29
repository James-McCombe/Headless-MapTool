# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [Parameter(Mandatory)] [ValidateNotNullOrEmpty()] [string] $ProductionArtifact,
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -ne 'Desktop') { throw 'Run this test from Windows PowerShell 5.1.' }
$buildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'ProductionArtifact.ps1')
. (Join-Path $PSScriptRoot 'Invoke-IsolatedPf2ePassive.ps1')

function Wait-ConnectedSmokeHost([string[]] $Expected, [int] $Seconds, [string] $TcpPhase) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($TcpPhase) {
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port $TcpPhase
        }
        $records = @(Read-IsolatedHostReport $hostReport)
        for ($i = 0; $i -lt $records.Count; $i++) {
            if ($i -ge $Expected.Count -or $records[$i].type -cne $Expected[$i]) {
                throw 'Unexpected host lifecycle record'
            }
        }
        if ($hostChild.Process.HasExited) { throw 'Owned host exited before the expected lifecycle record' }
        if ($records.Count -eq $Expected.Count) { return $records[-1] }
        Start-Sleep -Milliseconds 150
    } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
    throw 'Host lifecycle phase timed out'
}

function Wait-ConnectedSmokeMessage([string] $Property, [string] $Value, [int] $Seconds, [string] $TcpPhase) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $pending = $client.StandardOutput.ReadLineAsync()
        do {
            Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port $TcpPhase
            if ($hostChild.Process.HasExited) { throw 'Owned host exited during client IPC' }
            if ($pending.IsCompleted) { break }
            Start-Sleep -Milliseconds 100
        } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
        if (!$pending.IsCompleted) { break }
        $line = $pending.GetAwaiter().GetResult()
        if ($null -eq $line -or $line.Length -gt 65536) { throw 'Missing or oversized client JSON-lines record' }
        $record = ConvertFrom-Json -InputObject $line
        if ($record.event -cin @('runtime_error', 'connection_lost') -or
            ($record.event -ceq 'disconnected' -and !($Property -ceq 'event' -and $Value -ceq 'disconnected'))) {
            throw 'Unexpected client lifecycle event'
        }
        if ($record.$Property -ceq $Value) { return $record }
        if ($record.id) { throw 'Unexpected JSON-lines response ID' }
    } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
    throw 'Client JSON-lines phase timed out'
}

function Send-ConnectedSmokeControl($Process, [string] $Line) {
    # Use UTF-8 without a BOM for the native private pipe, including credentials.
    $bytes = [Text.Encoding]::UTF8.GetBytes($Line + "`n")
    $stream = $Process.StandardInput.BaseStream
    $stream.Write($bytes, 0, $bytes.Length)
    $stream.Flush()
}

function Test-ConnectedSmokeCredential([string] $Value) {
    return ![string]::IsNullOrEmpty($Value) -and $Value -notmatch '[\r\n\x00]'
}

$credential = [Environment]::GetEnvironmentVariable('MAPTOOL_GM_PASSWORD', 'Process')
if (!(Test-ConnectedSmokeCredential $credential)) {
    throw 'The owner session must supply a non-empty GM credential without CR, LF or NUL.'
}
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$jar = Join-Path $repo 'MapTool-1.18.9.jar'
$runtime = Resolve-ProductionArtifact $ProductionArtifact $jar $buildPaths.MapToolApp
$manifest = Join-Path $runtime.Root 'production.json'
$classes = Join-Path $runtime.Root 'classes'
$manifestHash = (Get-FileHash -LiteralPath $manifest).Hash
$java = (Resolve-Path -LiteralPath (Join-Path $buildPaths.JavaHome 'bin/java.exe')).Path
$outputRoot = Join-Path $repo 'artifacts/stage-5b5'
New-Item -ItemType Directory -Force -Path $outputRoot | Out-Null
Assert-PlainDirectory $outputRoot
$log = Join-Path $outputRoot ("lifecycle-" + [guid]::NewGuid().ToString('N') + '.jsonl')
[IO.File]::Open($log, [IO.FileMode]::CreateNew).Dispose()
function Write-ConnectedSmokeEvidence([string] $Type, [hashtable] $Data) {
    $record = [ordered]@{ observation = $Type; utc = [DateTime]::UtcNow.ToString('o'); data = $Data }
    [IO.File]::AppendAllText($log, (($record | ConvertTo-Json -Compress -Depth 6) + "`n"))
}

$hostStage = $null; $clientStage = $null; $builder = $null; $hostChild = $null; $client = $null
$hostId = 0; $clientId = 0; $port = 0
$phase = 'setup'
$success = $false
$buildTimedOut = $false
try {
    Write-ConnectedSmokeEvidence 'artifact' @{
        name = $runtime.Manifest.artifact; manifestSha256 = $manifestHash; classesSha256 = $runtime.Manifest.classesSha256
        mutationScope = 'disabled'; classpath = 'production classes, standalone JAR, ordered companion JARs'
    }
    $hostStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $clientStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $hostReport = Join-Path $hostStage.Root 'host.jsonl'
    $phase = 'host-build'
    # javac and its PowerShell parent receive no GM credential.
    $buildScript = @'
$ErrorActionPreference = 'Stop'
$build = & $env:SMOKE_BUILDER -Mutation -JavaHome $env:SMOKE_JDK -MapToolApp $env:SMOKE_APP -UpstreamSource $env:SMOKE_UPSTREAM -SyntheticHostBuildRoot $env:SMOKE_STAGE
$build | ConvertTo-Json -Compress
'@
    $buildStart = [Diagnostics.ProcessStartInfo]::new((Join-Path $PSHOME 'powershell.exe'))
    $buildStart.UseShellExecute = $false
    $buildStart.Arguments = '-NoProfile -NonInteractive -EncodedCommand ' +
        [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($buildScript))
    $buildStart.RedirectStandardInput = $true
    $buildStart.RedirectStandardOutput = $true
    $buildStart.RedirectStandardError = $true
    foreach ($key in @($buildStart.EnvironmentVariables.Keys)) {
        if ($key -ieq 'PSModulePath' -or $key -like 'MAPTOOL_*' -or
            $key -in @('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'JDK_JAVAC_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH')) {
            $buildStart.EnvironmentVariables.Remove($key)
        }
    }
    $buildStart.EnvironmentVariables['SMOKE_BUILDER'] = Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1'
    $buildStart.EnvironmentVariables['SMOKE_JDK'] = (Resolve-Path -LiteralPath $buildPaths.JavaHome).Path
    $buildStart.EnvironmentVariables['SMOKE_APP'] = (Resolve-Path -LiteralPath $buildPaths.MapToolApp).Path
    $buildStart.EnvironmentVariables['SMOKE_UPSTREAM'] = (Resolve-Path -LiteralPath $buildPaths.UpstreamSource).Path
    $buildStart.EnvironmentVariables['SMOKE_STAGE'] = $hostStage.Root
    $builder = Start-IsolatedProcess $hostStage $buildStart
    $builder.Process.StandardInput.Close()
    if (!$builder.Process.WaitForExit(90000)) {
        $buildTimedOut = $true
        throw 'Owned host build timed out. Retaining its owned stage.'
    }
    if ($builder.Process.ExitCode -ne 0) { throw 'Owned host build failed' }
    $build = ConvertFrom-Json -InputObject ($builder.Output.GetAwaiter().GetResult())
    $hostStage.ActiveProcess = $null

    $phase = 'host-startup'
    $hostChild = Start-IsolatedJava $build $hostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @(
        $hostReport, 'production-lifecycle')
    $hostId = $hostChild.Process.Id
    $playerCredential = New-IsolatedPassword
    while ($playerCredential -ceq $credential) { $playerCredential = New-IsolatedPassword }
    Send-ConnectedSmokeControl $hostChild.Process $credential
    Send-ConnectedSmokeControl $hostChild.Process $playerCredential
    $playerCredential = $null
    $ready = Wait-ConnectedSmokeHost @('ready') 90
    $port = [int]$ready.port
    if ($ready.address -cne '127.0.0.1' -or $port -lt 1 -or $port -gt 65535) { throw 'Invalid host listener report' }
    Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId 0 $port) $hostId 0 $port 'Unconnected'
    Write-ConnectedSmokeEvidence 'listener-owned' @{ hostPid = $hostId; address = '127.0.0.1'; port = $port }
    Send-ConnectedSmokeControl $hostChild.Process 'ADMIT'
    $null = Wait-ConnectedSmokeHost @('ready', 'admissionArmed') 15 'Unconnected'

    $phase = 'client-readiness'
    $data = Join-Path $clientStage.Root 'data'
    New-Item -ItemType Directory -Path $data | Out-Null
    $start = New-NativeProductionLaunch $java $runtime.ClassPath $data
    $start.WorkingDirectory = $clientStage.Root
    $start.Arguments = '-Djava.net.preferIPv4Stack=true -Xlog:class+load=info:file=origins.log ' + $start.Arguments
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    foreach ($key in @($start.EnvironmentVariables.Keys)) {
        if ($key -like 'MAPTOOL_*' -or $key -in @('JDK_JAVAC_OPTIONS', 'CLASSPATH')) { $start.EnvironmentVariables.Remove($key) }
    }
    $start.Arguments = ('-Duser.home="' + $clientStage.Root + '" -Djava.io.tmpdir="' + $clientStage.Root + '" ' + $start.Arguments)
    foreach ($key in @('USERPROFILE', 'APPDATA', 'LOCALAPPDATA', 'TEMP', 'TMP')) {
        $start.EnvironmentVariables[$key] = $clientStage.Root
    }
    $start.EnvironmentVariables['MAPTOOL_HOST'] = '127.0.0.1'
    $start.EnvironmentVariables['MAPTOOL_PORT'] = [string]$port
    $start.EnvironmentVariables['MAPTOOL_USERNAME'] = 'production-smoke-gm'
    try {
        $start.EnvironmentVariables['MAPTOOL_GM_PASSWORD'] = $credential
        $client = [Diagnostics.Process]::Start($start)
        $clientStage.ActiveProcess = $client
    } finally {
        $start.EnvironmentVariables.Remove('MAPTOOL_GM_PASSWORD')
        $credential = $null
    }
    $clientId = $client.Id
    $null = $client.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
    Write-ConnectedSmokeEvidence 'client-owned' @{ clientPid = $clientId }
    $campaign = Wait-ConnectedSmokeMessage 'event' 'campaign_initialized' 75 'Connecting'
    $clientReady = Wait-ConnectedSmokeMessage 'event' 'ready' 15 'Connecting'
    $admitted = Wait-ConnectedSmokeHost @('ready', 'admissionArmed', 'clientAdmitted') 15 'Connecting'
    if ($admitted.role -cne 'GM' -or $admitted.rosterCount -ne 2) { throw 'Server GM admission was not verified' }
    Write-ConnectedSmokeEvidence 'server-gm-admitted' @{ role = 'GM'; rosterCount = 2 }
    $mapId = 'A0000000000000000000000000000002'
    if ($campaign.data.id -cne 'A0000000000000000000000000000001' -or
        $campaign.data.landingMapId -cne $mapId -or $campaign.data.mapCount -ne 1 -or
        $clientReady.data.role -cne 'GM' -or $clientReady.data.connected -ne $true -or
        $clientReady.data.synchronizing -ne $false -or $clientReady.data.passiveRuntimeReady -ne $true -or
        $clientReady.data.executionReady -ne $false) { throw 'Unexpected synchronized client state' }
    Write-ConnectedSmokeEvidence 'campaign-synchronized' @{ mapCount = 1; role = 'GM'; executionReady = $false }
    $pair = @(Get-IsolatedPairTcpRows $hostId $clientId $port)
    Assert-IsolatedPairTcpState $pair $hostId $clientId $port 'Connected'
    $clientEndpoint = $pair | Where-Object ProcessId -eq $clientId
    Write-ConnectedSmokeEvidence 'tcp-established' @{
        hostPid = $hostId; clientPid = $clientId; address = '127.0.0.1'
        serverPort = $port; clientPort = $clientEndpoint.LocalPort
    }

    $phase = 'read-only-ipc'
    Send-ConnectedSmokeControl $client '{"id":"maps","operation":"list_maps","parameters":{}}'
    $maps = Wait-ConnectedSmokeMessage 'id' 'maps' 10 'Connected'
    if ($maps.success -ne $true -or @($maps.result).Count -ne 1 -or $maps.result[0].id -cne $mapId -or
        $maps.result[0].name -cne 'Synthetic vanilla map') { throw 'Unexpected list_maps result' }
    Write-ConnectedSmokeEvidence 'list-maps' @{ mapCount = 1; mapId = $mapId }

    $phase = 'client-shutdown'
    Send-ConnectedSmokeControl $client '{"id":"stop","operation":"shutdown","parameters":{}}'
    $ack = Wait-ConnectedSmokeMessage 'id' 'stop' 15 'Departing'
    if ($ack.success -ne $true -or $ack.result.accepted -ne $true) { throw 'Shutdown was not acknowledged' }
    Write-ConnectedSmokeEvidence 'shutdown-acknowledged' @{ accepted = $true }
    $disconnected = Wait-ConnectedSmokeMessage 'event' 'disconnected' 15 'Departing'
    if ($disconnected.data.transportAlive -ne $false) { throw 'Native transport did not report closed' }
    Write-ConnectedSmokeEvidence 'native-disconnected' @{ transportAlive = $false }
    $released = Wait-ConnectedSmokeHost @('ready', 'admissionArmed', 'clientAdmitted', 'clientDeparted') 15 'Departing'
    if ($released.rosterCount -ne 1 -or $released.getZoneCount -ne 0) { throw 'Unexpected server departure record' }
    Write-ConnectedSmokeEvidence 'server-released' @{ rosterCount = 1; remoteReads = 0 }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($hostChild.Process.HasExited) { throw 'Host exited before TCP departure could be observed' }
        $rows = @(Get-IsolatedPairTcpRows $hostId $clientId $port)
        Assert-IsolatedPairTcpState $rows $hostId $clientId $port 'Departing'
        $live = @($rows | Where-Object { $_.State -cne 'LISTENING' -and !($_.State -ceq 'TIME_WAIT' -and $_.ProcessId -eq 0) })
        if (!$live.Count) { break }
        Start-Sleep -Milliseconds 150
    } while ($clock.Elapsed.TotalSeconds -lt 15)
    Assert-IsolatedPairTcpState $rows $hostId $clientId $port 'Departed'
    Write-ConnectedSmokeEvidence 'tcp-pair-closed-host-listening' @{ port = $port }
    if (!$client.WaitForExit(10000) -or $client.ExitCode -ne 0) { throw 'Production client did not exit successfully' }
    Write-ConnectedSmokeEvidence 'client-exited' @{ pid = $clientId; exitCode = 0 }
    $originLog = Join-Path $clientStage.Root 'origins.log'
    foreach ($class in @('net.rptools.maptool.headless.NativeAdapter', 'net.rptools.maptool.client.MapTool',
            'net.rptools.maptool.client.MapToolClient')) {
        $pattern = '\[class,load\] ' + [regex]::Escape($class) + ' source: (file:/.*)$'
        $origins = @(Select-String -LiteralPath $originLog -Pattern $pattern -CaseSensitive)
        if ($origins.Count -ne 1 -or ([uri]$origins[0].Matches[0].Groups[1].Value).LocalPath.TrimEnd('\', '/') -ine $classes) {
            throw 'Unexpected production class origin'
        }
        Write-ConnectedSmokeEvidence 'production-class-origin' @{ class = $class; artifact = $runtime.Manifest.artifact }
    }

    $phase = 'host-shutdown'
    Send-ConnectedSmokeControl $hostChild.Process 'stop'
    if (!$hostChild.Process.WaitForExit(20000) -or $hostChild.Process.ExitCode -ne 0) { throw 'Host did not exit successfully' }
    $records = @(Read-IsolatedHostReport $hostReport -Complete)
    if (($records.type -join ',') -cne 'ready,admissionArmed,clientAdmitted,clientDeparted,shutdown') { throw 'Unexpected final host sequence' }
    $stopped = $records[-1]
    if ($stopped.admissionCount -ne 1 -or $stopped.departureCount -ne 1 -or
        $stopped.campaignUnchanged -ne $true -or $stopped.datastoreUnchanged -ne $true -or
        $stopped.remoteReads -ne 0 -or $stopped.acceptedWrites -ne 0 -or $stopped.wirePolicy -cne 'heartbeat-only') {
        throw 'Host preservation or wire policy assertion failed'
    }
    Write-ConnectedSmokeEvidence 'host-exited' @{ pid = $hostId; exitCode = 0; campaignUnchanged = $true; datastoreUnchanged = $true; wirePolicy = 'heartbeat-only' }
    Assert-IsolatedPairTcpState @(Get-IsolatedPairTcpRows $hostId $clientId $port) $hostId $clientId $port 'Closed'
    Write-ConnectedSmokeEvidence 'listener-closed' @{ port = $port }
    $success = $true
} catch {
    # Report fixed phase/category fields only. Never serialize raw stderr, command lines,
    # environment blocks, protocol bytes, or exceptions from the credential pipe.
    $networkIssue = $_.Exception.Message -cmatch 'TCP|listener'
    Write-ConnectedSmokeEvidence 'failure' @{ phase = $phase; networkAssertionFailed = $networkIssue }
    throw "Connected smoke test failed in $phase. Sanitized evidence: $log"
} finally {
    $credential = $null
    $playerCredential = $null
    $cleanup = !$buildTimedOut
    # If a startup helper failed before returning, the stage may still own a process.
    foreach ($stage in @($clientStage, $hostStage)) {
        if ($stage -and $stage.ActiveProcess -and
            ![object]::ReferenceEquals($stage.ActiveProcess, $client) -and
            !($hostChild -and [object]::ReferenceEquals($stage.ActiveProcess, $hostChild.Process)) -and
            !($builder -and [object]::ReferenceEquals($stage.ActiveProcess, $builder.Process))) {
            $cleanup = $false
        }
    }
    foreach ($process in @($client, $(if ($hostChild) { $hostChild.Process }), $(if ($builder -and !$buildTimedOut) { $builder.Process }))) {
        if ($process) {
            try { Stop-IsolatedChild ([pscustomobject]@{ Process = $process }) $false }
            catch { $cleanup = $false }
            finally { $process.Dispose() }
        }
    }
    # Stage ownership may remain with a process whose startup failed before returning.
    if ($cleanup) {
        foreach ($stage in @($clientStage, $hostStage)) {
            if (!$stage) { continue }
            try {
                Remove-IsolatedCampaignStage $stage.Root $stage.Parent
                if (Test-Path -LiteralPath $stage.Root) { throw 'Owned stage remains' }
            }
            catch { $cleanup = $false }
        }
    }
    $retained = @(foreach ($stage in @($clientStage, $hostStage)) {
        if ($stage -and (Test-Path -LiteralPath $stage.Root)) { $stage.Root }
    })
    Write-ConnectedSmokeEvidence 'cleanup' @{ completed = $cleanup; retainedStages = $retained }
    $preserved = (Get-FileHash -LiteralPath $manifest).Hash -ceq $manifestHash -and
        (Get-ProductionTreeHash $classes) -ceq $runtime.Manifest.classesSha256
    Write-ConnectedSmokeEvidence 'production-preserved' @{ verified = $preserved }
    if (!$cleanup -or !$preserved) { throw "Connected smoke cleanup or preservation failed. Sanitized evidence: $log" }
    if ($success) { Write-ConnectedSmokeEvidence 'pass' @{} }
}
Write-Host "Connected production smoke passed. Sanitized evidence: $log"
