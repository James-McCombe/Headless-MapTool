# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [Parameter(Mandatory)] [string] $ProductionArtifact,
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp,
    [Parameter(Mandatory)] [string] $UpstreamSource,
    [Parameter(Mandatory)] [string] $Campaign,
    [string] $ResourceManifest,
    [Parameter(Mandatory)] [string] $McpHostAssembly,
    [Parameter(Mandatory)] [string] $EvidenceDirectory,
    [switch] $NamespaceSetup,
    [switch] $FirstWrite,
    [switch] $ImageDictionary
)
$ErrorActionPreference = 'Stop'
if ($ImageDictionary) { $FirstWrite = $true }
if ($FirstWrite) { $NamespaceSetup = $true }
$buildPaths = @{ JavaHome = $JavaHome; MapToolApp = $MapToolApp; UpstreamSource = $UpstreamSource }
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
$jar = (Resolve-Path (Join-Path $PSScriptRoot '../../MapTool-1.18.9.jar')).Path
$campaignInput = (Resolve-Path -LiteralPath $Campaign).Path
$manifestInput = if ($ImageDictionary) { 'image-dict' } elseif ($FirstWrite) { 'first-write' } elseif ($NamespaceSetup) { 'namespace-setup' } else {
    (Resolve-Path -LiteralPath $ResourceManifest).Path
}
$hostAssembly = (Resolve-Path -LiteralPath $McpHostAssembly).Path
if (!$NamespaceSetup -and (Get-FileHash -LiteralPath $manifestInput -Algorithm SHA256).Hash -cne
        'D94B94EF23FCAB6E1AA3CDA807FC9B0A1175FD38D0B6954EB89F3FF1114FD2B0') {
    throw 'Unexpected reviewed resource manifest'
}
$expectedCampaign = '774AF724E9CF875A5D8AD8BCAFE39A33A2D95AAD80331EA61767F5511D1EB219'
if ((Get-FileHash -LiteralPath $campaignInput -Algorithm SHA256).Hash -cne $expectedCampaign) { throw 'Unexpected campaign input' }
$artifact = & {
    . (Join-Path $PSScriptRoot 'ProductionArtifact.ps1')
    Resolve-ProductionArtifact $ProductionArtifact $jar $buildPaths.MapToolApp -StandaloneOnly
}
if ($artifact.Manifest.companions.Count -ne 0) { throw 'Expected the standalone-only production artifact' }
$evidence = (New-Item -ItemType Directory -Path $EvidenceDirectory).FullName
$stages = @()
$driver = $null
$hostStage = $null
$clientStage = $null
try {
    $hostStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $stages += $hostStage
    $clientStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $stages += $clientStage
    $driverStage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
    $stages += $driverStage
    $hostBuild = & (Join-Path $PSScriptRoot 'Build-IsolatedHost.ps1') -Mutation @buildPaths -SyntheticHostBuildRoot $hostStage.Root
    $stageCampaign = Join-Path $hostStage.Root 'ReviewedCampaign.cmpgn'
    [IO.File]::Copy($campaignInput, $stageCampaign)
    if ((Get-FileHash -LiteralPath $stageCampaign -Algorithm SHA256).Hash -cne $expectedCampaign) { throw 'Unexpected disposable campaign copy' }
    $classDir = (New-Item -ItemType Directory -Path (Join-Path $clientStage.Root 'classes')).FullName
    $java = (Resolve-Path -LiteralPath (Join-Path $buildPaths.JavaHome 'bin/java.exe')).Path
    $javac = (Resolve-Path -LiteralPath (Join-Path $buildPaths.JavaHome 'bin/javac.exe')).Path
    $sources = @('src/isolatedHost/java/IsolatedNetworkGuard.java',
        'src/isolatedHost/java/IsolatedPreferencesFactory.java',
        'src/test/java/net/rptools/maptool/headless/NativeServerSnapshot.java',
        'src/test/java/net/rptools/maptool/headless/ConnectedLibraryTransferProbe.java') |
        ForEach-Object { Join-Path $PSScriptRoot $_ }
    & $javac '-proc:none' '-encoding' 'UTF-8' '-cp' $artifact.ClassPath '-d' $classDir @sources
    if ($LASTEXITCODE -ne 0) { throw 'Connected transfer test support compilation failed' }
    $productionClasses = $artifact.ClassPath.Split(';')[0]
    foreach ($compiled in Get-ChildItem -LiteralPath $classDir -Recurse -Filter '*.class') {
        if (Test-Path -LiteralPath (Join-Path $productionClasses ($compiled.FullName.Substring($classDir.Length + 1)))) {
            throw 'Test support overrides a production class'
        }
    }
    $clientBuild = [pscustomobject]@{ JavaExe = $java; ClassPath = "$($artifact.ClassPath);$classDir"; Production = $artifact; StandaloneJarIndex = 1 }
    $scenario = if ($ImageDictionary) { 'pf2e-image-dict' } elseif ($FirstWrite) { 'pf2e-first-write' } elseif ($NamespaceSetup) { 'pf2e-namespace-setup' } else { 'pf2e-library-transfer' }
    $hostLaunch = New-IsolatedJavaLaunch $hostBuild $hostStage 'host' 'net.rptools.maptool.isolatedhost.IsolatedHost' @(
        (Join-Path $hostStage.Root 'host.jsonl'), $scenario, $stageCampaign)
    $clientStage | Add-Member -NotePropertyMembers @{
        ReviewedProfile = 'pf2e-custom-v0-16-1'; ReviewedTransfer = $true
        TransferHostRoot = $hostStage.Root; TransferResourceManifest = $manifestInput
    }
    $clientLaunch = New-IsolatedJavaLaunch $clientBuild $clientStage 'client' 'net.rptools.maptool.headless.ConnectedLibraryTransferProbe' @(
        $hostStage.Root, $manifestInput) 1
    function ConvertTo-TransferLaunch($Launch) {
        $variables = @{}
        foreach ($key in $Launch.Start.EnvironmentVariables.Keys) { $variables[$key] = $Launch.Start.EnvironmentVariables[$key] }
        return @{
            file = $Launch.Start.FileName; working = $Launch.Start.WorkingDirectory
            arguments = @('-Xmx4g', ('-XX:ErrorFile=' + (Join-Path $Launch.Start.WorkingDirectory 'jvm-error.log'))) + $Launch.JavaArguments; environment = $variables
        }
    }
    $plan = Join-Path $driverStage.Root 'launch.json'
    $launchSpec = @{ host = ConvertTo-TransferLaunch $hostLaunch; client = ConvertTo-TransferLaunch $clientLaunch
        namespaceSetup = [bool]$NamespaceSetup; firstWrite = [bool]$FirstWrite; imageDictionary = [bool]$ImageDictionary }
    [IO.File]::WriteAllText($plan, ($launchSpec | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
    $assemblyPath = [Security.SecurityElement]::Escape($hostAssembly)
    $project = Join-Path $driverStage.Root 'TransferDriver.csproj'
    $projectXml = '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><OutputType>Exe</OutputType><TargetFramework>net10.0</TargetFramework><ImplicitUsings>enable</ImplicitUsings><Nullable>enable</Nullable><NuGetAudit>false</NuGetAudit></PropertyGroup><ItemGroup><Reference Include="MapTool.Console"><HintPath>' + $assemblyPath + '</HintPath></Reference></ItemGroup></Project>'
    [IO.File]::WriteAllText($project, $projectXml)
    [IO.File]::Copy((Join-Path $PSScriptRoot 'src/isolatedTransfer/Program.cs'), (Join-Path $driverStage.Root 'Program.cs'))
    $dotnet = (Get-Command dotnet -CommandType Application | Select-Object -First 1).Source
    & $dotnet build $project --nologo --source $driverStage.Root
    if ($LASTEXITCODE -ne 0) { throw 'C# transfer supervisor compilation failed' }
    $start = [Diagnostics.ProcessStartInfo]::new($dotnet)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.WorkingDirectory = $driverStage.Root
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.Arguments = ((Join-Path $driverStage.Root 'bin/Debug/net10.0/TransferDriver.dll'), $plan |
        ForEach-Object { ConvertTo-WindowsArgument $_ }) -join ' '
    foreach ($key in @($start.EnvironmentVariables.Keys)) {
        if ($key -like 'MAPTOOL_*' -or $key -in @('PSModulePath','CLASSPATH','JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','JDK_JAVAC_OPTIONS')) {
            $start.EnvironmentVariables.Remove($key)
        }
    }
    $driver = Start-IsolatedProcess $driverStage $start
    $driver.Process.StandardInput.Close()
    if (!$driver.Process.WaitForExit(310000)) { throw 'Transfer supervisor deadline expired' }
    [IO.File]::WriteAllText((Join-Path $evidence 'supervisor.jsonl'), $driver.Output.GetAwaiter().GetResult())
    [IO.File]::WriteAllText((Join-Path $evidence 'supervisor.stderr.log'), $driver.Error.GetAwaiter().GetResult())
    if ($driver.Process.ExitCode -ne 0) { throw 'Connected transfer did not qualify' }
    if ((Get-FileHash -LiteralPath $campaignInput -Algorithm SHA256).Hash -cne $expectedCampaign) { throw 'Original campaign identity changed' }
    Write-Output "Connected PF2e transfer passed. Evidence in $evidence"
} finally {
    if ($driver -and !$driver.Process.HasExited) { throw 'Transfer supervisor is still running; retained owned stages' }
    if ($hostStage) {
        foreach ($name in @('host.jsonl', 'host.stderr.log', 'host.stdout.log', 'jvm-error.log')) {
            $report = Join-Path $hostStage.Root $name
            if (Test-Path -LiteralPath $report) { Copy-Item -LiteralPath $report -Destination $evidence }
        }
    }
    if ($clientStage) {
        foreach ($name in @('transfer-failure.txt', 'snapshot-differences.json', 'transfer-proof.json', 'namespace-failure.json')) {
            $diagnostic = Join-Path $clientStage.Root $name
            if (Test-Path -LiteralPath $diagnostic) { Copy-Item -LiteralPath $diagnostic -Destination $evidence }
        }
    }
    foreach ($stage in $stages) { Remove-IsolatedCampaignStage $stage.Root $stage.Parent }
}
