# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [switch] $IncorrectCredential,
    [switch] $Mutation,
    [switch] $InteractiveLauncher,
    [switch] $EventFailure,
    [switch] $TransportLoss,
    [ValidateSet('application-library', 'application-library-context', 'application-library-missing',
        'application-library-bad-archive', 'application-library-bad-callback')]
    [string] $LibraryCase
)
$ErrorActionPreference = 'Stop'
$phase = 'setup'
$script:ipcLines = [Collections.Generic.List[string]]::new()
if ($InteractiveLauncher -and ($IncorrectCredential -or $Mutation)) {
    throw 'Use the interactive launcher check separately from the Java IPC cases.'
}
if (($EventFailure -or $TransportLoss) -and !$InteractiveLauncher -or ($EventFailure -and $TransportLoss)) {
    throw 'Run one failure case at a time through the interactive launcher.'
}
if ($LibraryCase -and (!$InteractiveLauncher -or $EventFailure -or $TransportLoss)) {
    throw 'Run the add-on case separately through the interactive launcher.'
}
if ($PSVersionTable.PSEdition -ne 'Desktop') { throw 'Run with Windows PowerShell 5.1.' }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1') -JavaHome $JavaHome `
    -MapToolApp $MapToolApp -UpstreamSource $UpstreamSource

function Send-Line($Process, [string] $Line) {
    $bytes = [Text.Encoding]::UTF8.GetBytes($Line + "`n")
    $Process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
    $Process.StandardInput.BaseStream.Flush()
}

function Read-Until($Process, [scriptblock] $Accept, [int] $Seconds = 75) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($clock.Elapsed.TotalSeconds -lt $Seconds) {
        $pending = $Process.StandardOutput.ReadLineAsync()
        if (!$pending.Wait([Math]::Max(100, ($Seconds - $clock.Elapsed.TotalSeconds) * 1000))) {
            throw 'Client IPC timed out'
        }
        $line = $pending.Result
        if ($null -eq $line) { throw "Client IPC ended unexpectedly during $phase" }
        $script:ipcLines.Add($line)
        $record = ConvertFrom-Json -InputObject $line
        if (& $Accept $record) { return $record }
    }
    throw 'Client IPC did not produce the expected record'
}

$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$jar = Join-Path $repo 'build/libs/headless-production.jar'
if (!(Test-Path -LiteralPath $jar)) { throw 'Build the Headless production JAR first.' }
$evidence = Join-Path $repo ('artifacts/hm06-4a-connect-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $evidence | Out-Null
$hostStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
$clientStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
$hostChild = $null; $client = $null
try {
    $build = & (Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1') -Mutation `
        -JavaHome $JavaHome -MapToolApp $MapToolApp -UpstreamSource $UpstreamSource `
        -SyntheticHostBuildRoot $hostStage.Root
    $hostReport = Join-Path $hostStage.Root 'host.jsonl'
    $hostChild = Start-IsolatedJava $build $hostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' `
        @($hostReport, $(if ($LibraryCase) { $LibraryCase }
            elseif ($Mutation) { 'application-connect-mutation' } else { 'application-connect' }))
    $secret = New-IsolatedPassword
    $playerSecret = New-IsolatedPassword
    Send-Line $hostChild.Process $secret
    Send-Line $hostChild.Process $playerSecret
    $playerSecret = $null
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $ready = @(Read-IsolatedHostReport $hostReport) | Where-Object type -eq 'ready' | Select-Object -First 1
        if ($ready) { break }
        if ($hostChild.Process.HasExited) { throw 'Disposable native host exited during startup' }
        Start-Sleep -Milliseconds 100
    } while ($clock.Elapsed.TotalSeconds -lt 90)
    if (!$ready) { throw 'Disposable native host did not become ready' }
    $port = [int] $ready.port
    Send-Line $hostChild.Process 'ADMIT'

    if ($InteractiveLauncher) {
        $phase = 'interactive launcher'
        $credentialForCheck = $secret
        $engine = $build.ClassPath.Split(';') | Where-Object { [IO.Path]::GetFileName($_) -eq 'MapTool-1.18.9.jar' } | Select-Object -First 1
        if (!$engine) { throw 'Pinned engine JAR not found in fixture build' }
        $testArgs = @($engine, $JavaHome, '--connect-port', $port)
        if ($EventFailure) { $testArgs += @('--failure-report', $hostReport) }
        if ($TransportLoss) { $testArgs += '--transport-loss' }
        if ($LibraryCase) { $testArgs += @('--library-case', $LibraryCase) }
        if ($LibraryCase -ceq 'application-library-context') { $testArgs += @('--mutation-report', $hostReport) }
        $secret | py -3 (Join-Path $PSScriptRoot 'Test-FileConnectConsole.py') @testArgs | ForEach-Object {
            if ($_ -ceq 'FAIL-EVENT' -or $_ -ceq 'CHECK-ALIVE') {
                if (!$EventFailure) { throw 'Unexpected failure control command' }
                Send-Line $hostChild.Process $_
            } elseif ($_ -ceq 'DROP-TRANSPORT') {
                if (!$TransportLoss) { throw 'Unexpected disconnect control command' }
                Send-Line $hostChild.Process $_
            } elseif ($_ -ceq 'CHECK-PROPERTY' -or $_ -ceq 'CHECK-MOVE') {
                if ($LibraryCase -cne 'application-library-context') { throw 'Unexpected mutation readback request' }
                Send-Line $hostChild.Process $_
            } else {
                Write-Output $_
            }
        }
        if ($LASTEXITCODE -ne 0) { throw 'Interactive launcher connection check failed' }
        Send-Line $hostChild.Process 'stop'
        if (!$hostChild.Process.WaitForExit(15000) -or $hostChild.Process.ExitCode -ne 0) {
            throw 'Disposable native host did not exit cleanly'
        }
        return
    }

    $build.ClassPath = "$jar;$($build.ClassPath)"
    $build.StandaloneJarIndex = 2
    $launch = New-IsolatedJavaLaunch $build $clientStage 'client' `
        'net.rptools.maptool.isolatedhost.IsolatedApplicationConnect' `
        @('--mode', 'application', '--startup', 'blank-campaign') $port
    $client = [Diagnostics.Process]::Start($launch.Start)
    $clientStage.ActiveProcess = $client
    $stderr = $client.StandardError.ReadToEndAsync()
    $phase = 'initial readiness'
    $null = Read-Until $client { param($r) $r.event -eq 'ready' } 90
    Send-Line $client ('{"id":"initial","operation":"get_campaign_info","parameters":{}}')
    $initial = Read-Until $client { param($r) $r.id -eq 'initial' }
    if (!$initial.success -or $initial.result.name -cne 'Default') { throw 'Blank personal GM baseline failed' }
    Send-Line $client ('{"id":"stale","operation":"file_connect_to_server","parameters":' +
        '{"expectedCampaignId":"00000000000000000000000000000000","expectedDirty":false,' +
        '"username":"production-smoke-gm","password":"unused","host":"127.0.0.1","port":51234}}')
    $stale = Read-Until $client { param($r) $r.id -eq 'stale' }
    if ($stale.success -or $stale.error.code -cne 'state_unavailable') { throw 'Stale campaign guard failed' }
    $passwordToSend = if ($IncorrectCredential) { New-IsolatedPassword } else { $secret }
    $credentialForCheck = $passwordToSend
    $request = @{ id = 'connect'; operation = 'file_connect_to_server'; parameters = @{
        expectedCampaignId = $initial.result.id; expectedDirty = $false;
        username = 'production-smoke-gm'; password = $passwordToSend; host = '127.0.0.1'; port = $port
    } } | ConvertTo-Json -Compress -Depth 5
    Send-Line $client $request
    $request = $null; $secret = $null; $passwordToSend = $null
    $phase = 'native connection'
    $result = Read-Until $client { param($r) $r.id -eq 'connect' } 90
    if ($IncorrectCredential) {
        if ($result.success -or $result.error.code -cne 'connection_failed') {
            throw 'Incorrect native GM credential was not rejected'
        }
        Send-Line $client '{"id":"failed-status","operation":"get_status","parameters":{}}'
        $failedStatus = Read-Until $client { param($r) $r.id -eq 'failed-status' }
        if (!$failedStatus.success -or $failedStatus.result.state -cne 'ApplicationUnavailable' `
                -or $failedStatus.result.connected) { throw 'Authentication failure state was not projected' }
        Send-Line $client '{"id":"shutdown","operation":"shutdown","parameters":{}}'
        $null = Read-Until $client { param($r) $r.id -eq 'shutdown' } 15
        if (!$client.WaitForExit(15000) -or $client.ExitCode -ne 0) { throw 'Rejected native client did not exit cleanly' }
        [pscustomobject]@{ result = 'PASS'; case = 'incorrect-credential';
            jarSha256 = (Get-FileHash $jar).Hash; clientExit = $client.ExitCode; evidence = $evidence } |
            ConvertTo-Json -Compress
        return
    }
    if (!$result.success) { throw ('Native direct connection failed: ' + ($result.error | ConvertTo-Json -Compress)) }
    Send-Line $client '{"id":"status","operation":"get_status","parameters":{}}'
    $status = Read-Until $client { param($r) $r.id -eq 'status' }
    if (!$status.success -or !$status.result.connected -or $status.result.state -cne 'ApplicationReady' `
            -or $status.result.role -cne 'GM' -or $status.result.windows -ne 0 `
            -or $status.result.mapLoadState -cne 'Loaded') {
        throw 'Remote session status did not settle'
    }
    Send-Line $client '{"id":"campaign","operation":"get_campaign_info","parameters":{}}'
    $campaign = Read-Until $client { param($r) $r.id -eq 'campaign' }
    if (!$campaign.success -or $campaign.result.id -cne $result.result.id -or $campaign.result.mapCount -ne 1) {
        throw 'Remote campaign identity did not settle'
    }
    Send-Line $client '{"id":"maps","operation":"list_maps","parameters":{}}'
    $maps = Read-Until $client { param($r) $r.id -eq 'maps' }
    if (!$maps.success -or @($maps.result).Count -ne 1 -or $maps.result[0].name -cne 'Synthetic vanilla map') {
        throw 'Remote campaign maps did not settle'
    }
    Send-Line $client '{"id":"selection","operation":"get_current_map","parameters":{}}'
    $selection = Read-Until $client { param($r) $r.id -eq 'selection' }
    if (!$selection.success -or $selection.result.mapId -cne $maps.result[0].id) {
        throw 'Native map selection did not settle'
    }
    Send-Line $client '{"id":"native-read","operation":"execute_native_line","parameters":{"mode":"expression","text":"getTokens(''json'')"}}'
    $nativeRead = Read-Until $client { param($r) $r.id -eq 'native-read' }
    if (!$nativeRead.success -or !$nativeRead.result.value) { throw 'Connected native line execution failed' }
    Send-Line $client '{"id":"property-read","operation":"execute_native_line","parameters":{"mode":"expression","text":"getProperty(''ConnectedWitness'',''A0000000000000000000000000000003'')"}}'
    $propertyRead = Read-Until $client { param($r) $r.id -eq 'property-read' }
    if (!$propertyRead.success) { throw 'Connected native property read failed' }
    if ($Mutation) {
        foreach ($case in @(
            @{ id = 'property-write'; text = "setProperty('HM064BWitness','connected','A0000000000000000000000000000003')"; signal = 'CHECK-PROPERTY'; observed = 'propertyVerified' },
            @{ id = 'token-move'; text = "moveToken(3,1,0,'A0000000000000000000000000000003')"; signal = 'CHECK-MOVE'; observed = 'movementVerified' }
        )) {
            $command = @{ id = $case.id; operation = 'execute_native_line'; parameters = @{
                mode = 'expression'; text = $case.text } } | ConvertTo-Json -Compress -Depth 4
            Send-Line $client $command
            $reply = Read-Until $client { param($r) $r.id -eq $case.id }
            if (!$reply.success) { throw ('Connected native mutation failed: ' + $case.id) }
            Send-Line $hostChild.Process $case.signal
            $watch = [Diagnostics.Stopwatch]::StartNew()
            do {
                $verified = @(Read-IsolatedHostReport $hostReport) | Where-Object type -eq $case.observed | Select-Object -First 1
                if ($verified) { break }
                if ($hostChild.Process.HasExited) { throw ('Disposable host exited during ' + $case.id) }
                Start-Sleep -Milliseconds 50
            } while ($watch.Elapsed.TotalSeconds -lt 20)
            if (!$verified) { throw ('Authoritative server readback missing after ' + $case.id) }
            if ($case.id -eq 'property-write') {
                Send-Line $client '{"id":"property-after","operation":"execute_native_line","parameters":{"mode":"expression","text":"getProperty(''HM064BWitness'',''A0000000000000000000000000000003'')"}}'
                $after = Read-Until $client { param($r) $r.id -eq 'property-after' }
                if (!$after.success -or $after.result.value -cne 'connected') {
                    throw 'Native client property did not agree with authoritative server'
                }
            }
        }
    }
    Send-Line $client '{"id":"shutdown","operation":"shutdown","parameters":{}}'
    $null = Read-Until $client { param($r) $r.id -eq 'shutdown' } 15
    if (!$client.WaitForExit(15000) -or $client.ExitCode -ne 0) { throw 'Remote client did not exit cleanly' }
    Send-Line $hostChild.Process 'stop'
    if (!$hostChild.Process.WaitForExit(15000) -or $hostChild.Process.ExitCode -ne 0) { throw 'Disposable host did not exit cleanly' }
    $hostResult = @(Read-IsolatedHostReport $hostReport -Complete) | Select-Object -Last 1
    if ($hostResult.type -cne 'shutdown' -or $hostResult.playerStatusFrames -ne 2 `
            -or $hostResult.assetRequests -ne 1) { throw 'Native server settlement evidence incomplete' }
    [pscustomobject]@{ result = 'PASS'; jarSha256 = (Get-FileHash $jar).Hash;
        campaignId = $result.result.id; role = $result.result.role; mapCount = @($maps.result).Count;
        playerStatusFrames = $hostResult.playerStatusFrames; assetRequests = $hostResult.assetRequests;
        nativeRead = $nativeRead.result.value; mutationVerified = [bool]$Mutation;
        clientExit = $client.ExitCode;
        hostExit = $hostChild.Process.ExitCode; evidence = $evidence } |
        ConvertTo-Json -Compress
} finally {
    $secret = $null
    if ($client -and !$client.HasExited) {
        try { Send-Line $client '{"id":"shutdown","operation":"shutdown","parameters":{}}' } catch { }
        if (!$client.WaitForExit(10000)) { $client.Kill(); $null = $client.WaitForExit(5000) }
    }
    if ($hostChild) { Stop-IsolatedChild $hostChild $true }
    if ($hostReport -and (Test-Path -LiteralPath $hostReport)) {
        Copy-Item -LiteralPath $hostReport -Destination (Join-Path $evidence 'host.jsonl')
    }
    [IO.File]::WriteAllLines((Join-Path $evidence 'client-ipc.jsonl'), $script:ipcLines)
    if ($client -and $stderr -and $stderr.IsCompleted) {
        [IO.File]::WriteAllText((Join-Path $evidence 'client-stderr.txt'), $stderr.GetAwaiter().GetResult())
    }
    if ($credentialForCheck) {
        foreach ($name in @('client-ipc.jsonl', 'client-stderr.txt')) {
            $file = Join-Path $evidence $name
            if ((Test-Path -LiteralPath $file) -and [IO.File]::ReadAllText($file).Contains($credentialForCheck)) {
                throw 'A disposable test credential appeared in native output'
            }
        }
    }
    $credentialForCheck = $null
    Write-Host "Focused connection evidence: $evidence; phase: $phase"
}
