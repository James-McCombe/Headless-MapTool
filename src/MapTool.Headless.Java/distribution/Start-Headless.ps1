# SPDX-License-Identifier: AGPL-3.0-or-later
[CmdletBinding(DefaultParameterSetName = 'Discover')]
param(
    [Parameter(Mandatory)] [string] $InstallationRoot,
    [Parameter(Mandatory)] [string] $Version,
    [Parameter(Mandatory)] [string] $PackageSha256,
    [Parameter(Mandatory)] [string] $MapToolVersion,
    [Parameter(Mandatory)] [string] $LockId,
    [Parameter(ParameterSetName = 'Executable', Mandatory)] [ValidateNotNullOrEmpty()] [string] $JavaExecutable,
    [Parameter(ParameterSetName = 'Home', Mandatory)] [ValidateNotNullOrEmpty()] [string] $JavaHome,
    [ValidateSet("Connected", "Offline")] [string] $Mode = "Connected",
    [string] $LibraryInput,
    [string] $LibrarySha256,
    [string] $LibraryNamespace,
    [string] $LibraryVersion,
    [Security.SecureString] $ActivationApproval,
    [switch] $AllowExperimental,
    [switch] $ForwardGmCredential
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'MapToolDependencies.ps1')
. (Join-Path $PSScriptRoot 'StandaloneAcquisition.ps1')

function New-HeadlessProcessStart([string] $Executable, [string] $Arguments) {
    $start = [Diagnostics.ProcessStartInfo]::new($Executable, $Arguments)
    $start.UseShellExecute = $false
    $start.WorkingDirectory = $session
    $start.EnvironmentVariables.Clear()
    $windows = [Environment]::GetFolderPath('Windows')
    if (!$windows) { throw 'Windows directory could not be resolved.' }
    $variables = @{
        SystemRoot = $windows
        WINDIR = $windows
        SystemDrive = [IO.Path]::GetPathRoot($windows).TrimEnd('\')
        PATH = ((Split-Path $Executable -Parent), (Join-Path $windows 'System32'), $windows) -join ';'
        USERPROFILE = $homePath
        HOME = $homePath
        APPDATA = $roaming
        LOCALAPPDATA = $local
        TEMP = $tempPath
        TMP = $tempPath
    }
    foreach ($key in $variables.Keys) { $start.EnvironmentVariables[$key] = $variables[$key] }
    $start
}

function Stop-HeadlessChild([Diagnostics.Process] $Process) {
    if (!$Process.HasExited) {
        try { $Process.Kill() }
        catch [InvalidOperationException] { if (!$Process.HasExited) { throw } }
        if (!$Process.WaitForExit(5000)) { throw 'Owned child did not exit within the termination deadline.' }
    }
}

function Read-HeadlessJava([string] $Path) {
    $executable = (Get-MapToolPlainItem $Path $false).FullName
    $start = New-HeadlessProcessStart $executable '-XshowSettings:properties -version'
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $probe = [Diagnostics.Process]::Start($start)
    try {
        $probe.StandardInput.Close()
        $streams = @($probe.StandardOutput, $probe.StandardError)
        $reads = @($null, $null)
        $buffers = @([char[]]::new(1024), [char[]]::new(1024))
        $diagnostics = [Text.StringBuilder]::new()
        $received = 0
        for ($i = 0; $i -lt $streams.Count; $i++) {
            $reads[$i] = $streams[$i].ReadAsync($buffers[$i], 0, $buffers[$i].Length)
        }
        $timer = [Diagnostics.Stopwatch]::StartNew()
        while ($reads[0] -or $reads[1] -or !$probe.HasExited) {
            if ($timer.ElapsedMilliseconds -ge 10000) { throw 'Java version probe timed out.' }
            for ($i = 0; $i -lt $streams.Count; $i++) {
                if (!$reads[$i] -or !$reads[$i].IsCompleted) { continue }
                $count = $reads[$i].GetAwaiter().GetResult()
                $received += $count
                if ($received -gt 32768) { throw 'Java version probe exceeded its output limit.' }
                if ($count -eq 0) { $reads[$i] = $null; continue }
                if ($i -eq 1) { $null = $diagnostics.Append($buffers[$i], 0, $count) }
                $reads[$i] = $streams[$i].ReadAsync($buffers[$i], 0, $buffers[$i].Length)
            }
            Start-Sleep -Milliseconds 10
        }
        if ($probe.ExitCode -ne 0) { throw 'Java version probe failed.' }
        $properties = @{}
        foreach ($line in ($diagnostics.ToString() -split '\r?\n')) {
            if ($line -cmatch '^\s*(java\.specification\.version|java\.runtime\.version|java\.vendor|os\.arch)\s*=\s*([A-Za-z0-9 ._()+-]{1,120})$') {
                $properties[$Matches[1]] = $Matches[2].Trim()
            }
        }
        if ($properties['java.specification.version'] -cne '21') {
            throw 'Java 21 is required. The selected executable reported a different or unknown Java major version.'
        }
        if ($properties['os.arch'] -cnotin @('amd64', 'x86_64') -or
            !$properties['java.runtime.version'] -or !$properties['java.vendor']) {
            throw 'Java must report its vendor, runtime version and a Windows x64-compatible architecture.'
        }
        [pscustomobject]@{
            Executable = $executable
            Vendor = $properties['java.vendor']
            RuntimeVersion = $properties['java.runtime.version']
            Architecture = $properties['os.arch']
        }
    } finally {
        try { Stop-HeadlessChild $probe } finally { $probe.Dispose() }
    }
}

function Select-HeadlessJava {
    if ($PSCmdlet.ParameterSetName -ceq 'Executable') { return Read-HeadlessJava $JavaExecutable }
    if ($PSCmdlet.ParameterSetName -ceq 'Home') { return Read-HeadlessJava (Join-Path $JavaHome 'bin/java.exe') }

    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += Join-Path $env:JAVA_HOME 'bin/java.exe' }
    $candidates += @(Get-Command java.exe -CommandType Application -All -ErrorAction SilentlyContinue | ForEach-Object Source)
    $firstCompatible = $null
    foreach ($candidate in ($candidates | Select-Object -Unique)) {
        try { $information = Read-HeadlessJava $candidate }
        catch {
            [Console]::Error.WriteLine("Java discovery skipped a candidate: $($_.Exception.Message)")
            continue
        }
        # Adoptium's java.vendor generally identifies the vendor rather than the distribution.
        if ($information.Vendor -match 'Adoptium|Temurin') { return $information }
        if (!$firstCompatible) { $firstCompatible = $information }
    }
    if ($firstCompatible) { return $firstCompatible }
    throw 'Compatible Windows x64 Java 21 was not found. Supply -JavaExecutable or -JavaHome.'
}

function Wait-HeadlessIo([Threading.Tasks.Task] $Task, [Diagnostics.Process] $Process) {
    while (!$Task.IsCompleted) {
        if ($Process.WaitForExit(25)) { return $false }
    }
    if ($Process.HasExited) { return $false }
    $null = $Task.GetAwaiter().GetResult()
    return $true
}

function Invoke-HeadlessProtocol([Diagnostics.Process] $Process) {
    $inputStream = [Console]::OpenStandardInput()
    $childInput = $Process.StandardInput.BaseStream
    $buffer = [byte[]]::new(8192)
    while (!$Process.HasExited) {
        # Pass through raw UTF-8 bytes and flush each chunk, even while the consumer keeps stdin open.
        $read = $inputStream.ReadAsync($buffer, 0, $buffer.Length)
        if (!(Wait-HeadlessIo $read $Process)) { break }
        $count = $read.Result
        if ($count -eq 0) {
            $childInput.Close()
            if (!$Process.WaitForExit(10000)) {
                Stop-HeadlessChild $Process
                [Console]::Error.WriteLine('Headless exceeded the stdin-close shutdown deadline.')
                return 124
            }
            break
        }
        try {
            if (!(Wait-HeadlessIo ($childInput.WriteAsync($buffer, 0, $count)) $Process)) { break }
            if (!(Wait-HeadlessIo ($childInput.FlushAsync()) $Process)) { break }
        } catch [IO.IOException] {
            if (!$Process.WaitForExit(1000)) { throw }
            break
        }
    }
    return $Process.ExitCode
}

function Remove-OwnedHeadlessSession([string] $Path, [string] $Parent) {
    $owned = Get-MapToolPlainItem $Path $true
    if ($owned.FullName -cne $Path -or $owned.Parent.FullName -cne $Parent) { throw 'Unexpected session ownership path.' }
    $pending = [Collections.Generic.Stack[IO.DirectoryInfo]]::new()
    $pending.Push($owned)
    while ($pending.Count) {
        foreach ($entry in $pending.Pop().EnumerateFileSystemInfos()) {
            if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Session contains a reparse point.' }
            if ($entry -is [IO.DirectoryInfo]) { $pending.Push($entry) }
        }
    }
    [IO.Directory]::Delete($owned.FullName, $true)
}

$session = $null
$approval = $null
$approvalName = 'MAPTOOL_OFFLINE_ACTIVATION_APPROVAL'
$process = $null
$exitCode = 1
try {
    if (!$AllowExperimental) { throw 'This prototype requires explicit -AllowExperimental selection.' }
    if ($MapToolVersion -cne '1.18.9') { throw 'Select the exact admitted MapTool release 1.18.9.' }
    if ($Mode -eq 'Offline' -and $ForwardGmCredential) {
        throw 'Offline mode cannot forward a GM credential.'
    }
    $root = (Get-MapToolPlainItem $InstallationRoot $true).FullName
    $selection = @{
        InstallationRoot = $root
        Version = $Version
        PackageSha256 = $PackageSha256
        LockId = $LockId
    }
    $runtime = & (Join-Path $PSScriptRoot 'Install-HeadlessPackage.ps1') @selection
    if ($Mode -notin $runtime.StartupModes) {
        throw "Startup mode $Mode is not supported by the selected Headless package."
    }

    $libraryKeys = @('LibraryInput', 'LibrarySha256', 'LibraryNamespace', 'LibraryVersion')
    $libraryCount = 0
    foreach ($key in $libraryKeys) { if ($PSBoundParameters.ContainsKey($key)) { $libraryCount++ } }
    $hasApproval = $PSBoundParameters.ContainsKey('ActivationApproval')
    $libraryArguments = ''
    if ($libraryCount -or $hasApproval) {
        if ($Mode -ne 'Offline' -or !$runtime.PSObject.Properties['ImplementedCapabilities'] -or
            'libraryPreparation' -cnotin $runtime.ImplementedCapabilities) {
            throw 'Library authorization requires offline mode and a package with library preparation support.'
        }
        if ($libraryCount -ne $libraryKeys.Count) { throw 'Supply all four library authorization settings.' }
        if ($LibraryInput -notmatch '\A[A-Z]:\\[^\r\n\x00"]+\.mtlib\z' -or
            $LibrarySha256 -cnotmatch '\A[A-Fa-f0-9]{64}\z' -or
            $LibraryNamespace -cnotmatch '\A[A-Za-z][A-Za-z0-9-]*(?:\.[A-Za-z0-9][A-Za-z0-9-]*)*\z' -or
            $LibraryNamespace.Length -gt 128 -or [string]::IsNullOrWhiteSpace($LibraryVersion) -or
            $LibraryVersion.Length -gt 128 -or $LibraryVersion -match '[\r\n\x00"]') {
            throw 'Invalid offline library authorization settings.'
        }
        if ($LibraryNamespace -match '\A(?:(?:rptools|maptool|maptools|internal|builtin|standard)(?:\.|\z)|tokentool\.|net\.rptools\.)') {
            throw 'Reserved offline library namespace.'
        }
        if ((Get-FileHash -LiteralPath (Get-MapToolPlainItem $LibraryInput $false).FullName -Algorithm SHA256).Hash -ine $LibrarySha256) {
            throw 'Offline library archive SHA-256 does not match the authorized identity.'
        }
        # Double trailing backslashes before the closing Windows argument quote.
        $quotedVersion = $LibraryVersion -replace '(\\+)$', '$1$1'
        $libraryArguments = ' --library-input "' + $LibraryInput + '" --library-sha256 ' + $LibrarySha256 +
            ' --library-namespace ' + $LibraryNamespace + ' --library-version "' + $quotedVersion + '"'
        if ($hasApproval) {
            if ('explicitLibraryActivation' -cnotin $runtime.ImplementedCapabilities -or
                $LibrarySha256 -ine '1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40' -or
                $LibraryNamespace -cne 'org.headless.activation' -or $LibraryVersion -cne '1.0.0') {
                throw 'Activation approval requires the reviewed activation archive.'
            }
            if ($null -eq $ActivationApproval -or $ActivationApproval.Length -ne 64) {
                throw 'Activation approval must contain exactly 64 hexadecimal characters.'
            }
            $secret = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($ActivationApproval)
            try { $approval = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($secret) }
            finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($secret) }
            if (![regex]::IsMatch($approval, '\A[0-9A-Fa-f]{64}\z')) {
                throw 'Activation approval must contain exactly 64 hexadecimal characters.'
            }
            # dev.3 requires the pinned archive's reviewed asset key at startup.
            $libraryArguments += ' --library-activation-asset-key 61c47033f8061a6507529515d5eeac7c'
        }
    }

    $sessions = Initialize-MapToolCacheDirectory (Join-Path $root 'sessions')
    $newSession = Join-Path $sessions ([Guid]::NewGuid().ToString('N'))
    $session = (New-Item -ItemType Directory -Path $newSession).FullName
    $homePath = Join-Path $session 'home'
    $roaming = Join-Path $homePath 'Roaming'
    $local = Join-Path $homePath 'Local'
    $tempPath = Join-Path $session 'tmp'
    $data = Join-Path $session 'data'
    $logs = Join-Path $session 'logs'
    $null = New-Item -ItemType Directory -Path $homePath, $roaming, $local, $tempPath, $data, $logs

    $java = Select-HeadlessJava
    $identity = "Java $($java.Vendor) $($java.RuntimeVersion) $($java.Architecture)"
    [Console]::Error.WriteLine("$identity; session $session")
    [IO.File]::WriteAllLines((Join-Path $session 'java.txt'), @($identity, $java.Executable))
    $arguments = @(
        '-Djava.awt.headless=true', '-Dmaptool.stageOne=true', '-Dmaptool.mcpObserver=true',
        '-Dfile.encoding=UTF-8', '--add-opens=java.base/java.util=ALL-UNNAMED',
        '--add-opens=java.desktop/java.awt=ALL-UNNAMED',
        ('"-Duser.home=' + $homePath + '"'), ('"-Djava.io.tmpdir=' + $tempPath + '"'),
        ('"-DMAPTOOL_DATADIR=' + $data + '"'), ('"-DMAPTOOL_LOGDIR=' + $logs + '"'),
        '-cp', ('"' + $runtime.ClassPath + '"'), 'net.rptools.maptool.headless.NativeAdapter'
    ) -join ' '
    if ($Mode -eq 'Offline') { $arguments += ' --mode offline' + $libraryArguments }
    $start = New-HeadlessProcessStart $java.Executable $arguments
    $start.RedirectStandardInput = $true
    if ($Mode -eq 'Connected') {
        foreach ($key in @('MAPTOOL_HOST', 'MAPTOOL_PORT', 'MAPTOOL_USERNAME')) {
            $value = [Environment]::GetEnvironmentVariable($key)
            if ($null -ne $value) { $start.EnvironmentVariables[$key] = $value }
        }
    }
    if ($ForwardGmCredential) {
        $credentialName = 'MAPTOOL_GM_PASSWORD'
        $credential = [Environment]::GetEnvironmentVariable($credentialName)
        if ([string]::IsNullOrEmpty($credential)) { throw 'The requested GM credential is unavailable.' }
        $start.EnvironmentVariables[$credentialName] = $credential
        $credential = $null
    }
    # .NET Framework creates its stdin writer using the console encoding and
    # can emit a BOM before the first byte. Use BOM-free UTF-8 just for startup.
    $consoleEncoding = [Console]::InputEncoding
    try {
        [Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
        if ($hasApproval) { $start.EnvironmentVariables[$approvalName] = $approval }
        $process = [Diagnostics.Process]::Start($start)
    } finally {
        [Console]::InputEncoding = $consoleEncoding
        $start.EnvironmentVariables.Remove('MAPTOOL_GM_PASSWORD')
        $start.EnvironmentVariables.Remove($approvalName)
        $approval = $null
    }
    $exitCode = Invoke-HeadlessProtocol $process
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
} finally {
    $approval = $null
    if ($process) {
        try { Stop-HeadlessChild $process }
        catch { $exitCode = 1; [Console]::Error.WriteLine($_.Exception.Message) }
        finally { $process.Dispose() }
    }
    if ($session -and $exitCode -eq 0) {
        try { Remove-OwnedHeadlessSession $session $sessions }
        catch { $exitCode = 1; [Console]::Error.WriteLine($_.Exception.Message) }
    }
    if ($session -and $exitCode -ne 0) { [Console]::Error.WriteLine("Retained failed session: $session") }
}
exit $exitCode
