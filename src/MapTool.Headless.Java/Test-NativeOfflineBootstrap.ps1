# SPDX-License-Identifier: AGPL-3.0-or-later
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $HeadlessJar,
    [Parameter(Mandatory)] [string] $StandaloneJar,
    [Parameter(Mandatory)] [string] $EvidenceDirectory,
    [switch] $TracePreferenceNetworkCheck,
    [switch] $SessionLocalLogging,
    [switch] $ImageIoMemoryCache
)
$ErrorActionPreference = 'Stop'
if ($SessionLocalLogging -and !$TracePreferenceNetworkCheck -and !$ImageIoMemoryCache) {
    throw 'Select a preference diagnostic or the corrected bootstrap sequence.'
}
if ($ImageIoMemoryCache -and !$SessionLocalLogging) {
    throw 'The corrected bootstrap sequence requires session-local logging.'
}

$headless = (Get-Item -LiteralPath $HeadlessJar).FullName
$standalone = (Get-Item -LiteralPath $StandaloneJar).FullName
$headlessHash = 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072'
$standaloneHash = '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9'
function Assert-BootstrapArtifacts {
    if ((Get-FileHash -LiteralPath $headless -Algorithm SHA256).Hash -cne $headlessHash -or
        (Get-FileHash -LiteralPath $standalone -Algorithm SHA256).Hash -cne $standaloneHash) {
        throw 'Unexpected Headless or standalone JAR identity.'
    }
}

Assert-BootstrapArtifacts
$release = Get-Content -LiteralPath (Join-Path $JavaHome 'release')
foreach ($entry in @('IMPLEMENTOR="Eclipse Adoptium"', 'JAVA_RUNTIME_VERSION="21.0.13.1+2-LTS"', 'OS_ARCH="x86_64"')) {
    if ($release -cnotcontains $entry) { throw 'The reference Windows x64 Temurin toolchain is required.' }
}
$java = (Get-Item -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).FullName
$javac = (Get-Item -LiteralPath (Join-Path $JavaHome 'bin/javac.exe')).FullName
if (Test-Path -LiteralPath $EvidenceDirectory) { throw 'Choose a new evidence directory.' }
$evidence = (New-Item -ItemType Directory -Path $EvidenceDirectory).FullName
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
$compileStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
$utf8 = [Text.UTF8Encoding]::new($false)

function Save-BootstrapOutput($Child, [string] $Name) {
    $output = $Child.Output.GetAwaiter().GetResult()
    [IO.File]::WriteAllText((Join-Path $evidence "$Name.stdout.log"), $output, $utf8)
    [IO.File]::WriteAllText((Join-Path $evidence "$Name.stderr.log"), $Child.Error.GetAwaiter().GetResult(), $utf8)
    $output
}

function Invoke-BootstrapProbe([string] $Action) {
    $stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $child = $null
    $passed = $false
    try {
        $launch = New-IsolatedJavaLaunch $build $stage 'offline' 'net.rptools.maptool.headless.OfflineBootstrapProbe' @($Action)
        $launch.Start.Arguments = '-Xlog:class+init=info:file=class-init.log -Djava.awt.headless=true -Dmaptool.stageOne=true -Duser.language=en -Duser.country=US ' + $launch.Start.Arguments
        if ($TracePreferenceNetworkCheck -or $ImageIoMemoryCache) {
            $launch.Start.Arguments = '-Disolated.traceFirstNetworkCheck=true -Disolated.traceProtectedWrites=true ' + $launch.Start.Arguments
        }
        if ($SessionLocalLogging) {
            $launch.Start.Arguments = '-Disolated.sessionLocalLogging=true ' + $launch.Start.Arguments
        }
        if ($ImageIoMemoryCache) {
            $launch.Start.Arguments = '-Disolated.imageIoMemoryCache=true ' + $launch.Start.Arguments
        }
        $child = Start-IsolatedProcess $stage $launch.Start
        $child.Process.StandardInput.Close()
        if (!$child.Process.WaitForExit(25000)) {
            Stop-IsolatedChild $child $false
            throw "Bootstrap $Action timed out."
        }
        $output = Save-BootstrapOutput $child $Action
        Write-Host "$Action pid=$($child.Process.Id) exit=$($child.Process.ExitCode)"
        if ($child.Process.ExitCode -ne 0 -or $output -cnotmatch "(?m)^PASS $Action windows=0 networkChecks=0 protectedWrites=0\r?$") {
            throw "Bootstrap $Action failed. See its saved stdout and stderr."
        }
        $classLog = Join-Path $stage.Root 'class-init.log'
        if ($SessionLocalLogging) {
            $hostnameDiscovery = Select-String -LiteralPath $classLog -Pattern "Initializing 'org/apache/logging/log4j/core/util/NetUtils'"
            if ($hostnameDiscovery) { throw 'Log4j hostname discovery helper initialized with the session configuration.' }
            $loggerEvidence = @(Select-String -LiteralPath $classLog -Pattern "Initializing '.*(?:Configurator|LoggerContext|ConsoleAppender|IsolatedPreferencesFactory)'")
            $loggerEvidence.Line | Set-Content -LiteralPath (Join-Path $evidence "$Action.logging-classes.log") -Encoding UTF8
        }
        # Match exact initialized classes plus the asynchronous server/repository fallback worker.
        $forbidden = 'Initializing ''(?:net/rptools/maptool/server/MapToolServer|net/rptools/maptool/client/MapToolClient|net/rptools/clientserver/ConnectionFactory|net/rptools/clientserver/simple/connection/(?:DirectConnection|SocketConnection)|java/util/prefs/(?:WindowsPreferences|FileSystemPreferences)|net/rptools/maptool/model/AssetLoader\$ImageRetrievalRequest)'''
        $initialized = @(Select-String -LiteralPath $classLog -Pattern $forbidden)
        if ($initialized) { throw "Bootstrap $Action initialized an excluded native service." }
        $factory = @(Select-String -LiteralPath $classLog -Pattern "Initializing 'net/rptools/maptool/model/CampaignFactory'")
        if (($Action -ceq 'campaign') -ne ($factory.Count -eq 1)) { throw "Unexpected CampaignFactory initialization in $Action." }
        $passed = $true
        $output.TrimEnd() | Write-Host
        return ($output -split '\r?\n' | Where-Object { $_ -clike 'GRASS *' })
    } finally {
        if ($child) {
            Stop-IsolatedChild $child $false
            $null = Save-BootstrapOutput $child $Action
            $stage.ActiveProcess = $null
            $child.Process.Dispose()
        }
        if (!$passed -and (Test-Path -LiteralPath (Join-Path $stage.Root 'class-init.log'))) {
            Copy-Item -LiteralPath (Join-Path $stage.Root 'class-init.log') -Destination (Join-Path $evidence "$Action.class-init.log")
        }
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
        Write-Host "$Action stage removed: $($stage.Root)"
    }
}

$compiler = $null
try {
    $classes = (New-Item -ItemType Directory -Path (Join-Path $compileStage.Root 'classes')).FullName
    $sources = @(
        (Join-Path $PSScriptRoot 'src/offlineBootstrap/java/OfflineBootstrapProbe.java'),
        (Join-Path $PSScriptRoot 'src/isolatedHost/java/IsolatedNetworkGuard.java'),
        (Join-Path $PSScriptRoot 'src/isolatedHost/java/IsolatedPreferencesFactory.java')
    )
    $start = [Diagnostics.ProcessStartInfo]::new($javac)
    $start.UseShellExecute = $false
    $start.WorkingDirectory = $compileStage.Root
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.Arguments = (@('-proc:none', '-encoding', 'UTF-8', '-cp', "$headless;$standalone", '-d', $classes) + $sources |
        ForEach-Object { ConvertTo-WindowsArgument $_ }) -join ' '
    $start.EnvironmentVariables.Clear()
    $windows = [Environment]::GetFolderPath('Windows')
    $start.EnvironmentVariables['SystemRoot'] = $windows
    $start.EnvironmentVariables['WINDIR'] = $windows
    $start.EnvironmentVariables['PATH'] = ((Split-Path $javac -Parent) + ";$windows\System32")
    foreach ($key in @('TMP', 'TEMP', 'USERPROFILE', 'APPDATA', 'LOCALAPPDATA')) {
        $start.EnvironmentVariables[$key] = $compileStage.Root
    }
    $compiler = Start-IsolatedProcess $compileStage $start
    $compiler.Process.StandardInput.Close()
    if (!$compiler.Process.WaitForExit(45000)) {
        Stop-IsolatedChild $compiler $false
        throw 'Bootstrap probe compilation timed out.'
    }
    $null = Save-BootstrapOutput $compiler 'javac'
    if ($compiler.Process.ExitCode -ne 0) { throw 'Bootstrap probe compilation failed. See javac.stderr.log.' }

    $build = [pscustomobject]@{ JavaExe = $java; ClassPath = "$headless;$standalone;$classes" }
    Write-Host "Classpath: $($build.ClassPath)"
    $null = Invoke-BootstrapProbe 'write-preferences'
    if ($TracePreferenceNetworkCheck) { return }
    $null = Invoke-BootstrapProbe 'read-preferences'
    $asset = Invoke-BootstrapProbe 'asset'
    $campaignAsset = Invoke-BootstrapProbe 'campaign'
    if (!$asset -or $asset -cne $campaignAsset) { throw 'Asset identity differed between prerequisite and campaign runs.' }
} finally {
    if ($compiler) {
        Stop-IsolatedChild $compiler $false
        $compileStage.ActiveProcess = $null
        $compiler.Process.Dispose()
    }
    Remove-IsolatedCampaignStage $compileStage.Root $compileStage.Parent
    Write-Host "Compilation stage removed: $($compileStage.Root)"
    Assert-BootstrapArtifacts
    Write-Host 'Both pinned JARs unchanged.'
}
