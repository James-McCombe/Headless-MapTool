# SPDX-License-Identifier: AGPL-3.0-or-later
param(
    [Parameter(Mandatory)] [ValidateNotNullOrEmpty()] [string] $ProductionArtifact,
    [Parameter(Mandatory)] [string] $JavaHome,
    [Parameter(Mandatory)] [string] $MapToolApp
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ProductionArtifact.ps1')

$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$runtime = Resolve-ProductionArtifact $ProductionArtifact (Join-Path $repo 'MapTool-1.18.9.jar') $MapToolApp
$entries = $runtime.ClassPath.Split(';')
$productionClasses = $entries[0]
$manifestPath = Join-Path $runtime.Root 'production.json'
$manifestHash = (Get-FileHash -LiteralPath $manifestPath).Hash
$java = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe')).Path
$javac = (Resolve-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe')).Path
. (Join-Path $PSScriptRoot 'Invoke-IsolatedCampaign.ps1')
$utf8 = [Text.UTF8Encoding]::new($false)
$source = Join-Path $PSScriptRoot 'src'
$mutationSource = Join-Path $source 'isolatedMutation'
$package = 'net/rptools/maptool/headless'
$compileOnly = @('NativeExecution', 'NativeAdapter', 'NativeMutationIpc')
$productionFiles = @(Get-ChildItem -LiteralPath $productionClasses -Recurse -Force -File)
$productionPaths = @{}
foreach ($file in $productionFiles) {
    $productionPaths.Add($file.FullName.Substring($productionClasses.Length + 1), $true)
}

$stage = New-IsolatedEmptyStage ([IO.Path]::GetTempPath())
$compiler = $null
$child = $null
try {
    $support = Join-Path $stage.Root 'classes'
    $patchRoot = Join-Path $stage.Root "compile-only/$package"
    New-Item -ItemType Directory -Path $support, $patchRoot | Out-Null

    # The existing fixture shares sources with other synthetic scenarios that
    # call these test-only APIs. Their overlays are compiler inputs only.
    $sources = foreach ($name in $compileOnly) {
        $inputFile = Join-Path $source "main/java/$package/$name.java"
        $stagedFile = Join-Path $patchRoot "$name.java"
        [IO.File]::WriteAllText($stagedFile, [IO.File]::ReadAllText($inputFile).Replace("`r`n", "`n"), $utf8)
        $stagedFile
    }
    Push-Location -LiteralPath $stage.Root
    try {
        foreach ($patch in @('ordinary-execution.patch', 'combined-adapter.patch')) {
            & git apply --no-index --directory=compile-only (Join-Path $mutationSource "client/$patch")
            if ($LASTEXITCODE -ne 0) { throw "Smoke fixture compile-time patch failed: $patch" }
        }
    } finally { Pop-Location }

    $sources += @('IsolatedNetworkGuard', 'IsolatedPreferencesFactory') | ForEach-Object {
        Join-Path $source "isolatedHost/java/$_.java"
    }
    $sources += @(Get-ChildItem -LiteralPath (Join-Path $mutationSource 'common'), (Join-Path $mutationSource 'client') -File -Filter '*.java' |
        Where-Object Name -NotLike '*Tests.java' | ForEach-Object FullName)
    $sources += Join-Path $mutationSource 'client/IsolatedCombinedTests.java'
    $sources += Join-Path $source "test/java/$package/NativeConnectedTransportTests.java"

    $compilerArgs = Join-Path $stage.Root 'javac.args'
    $argsToCompile = @('-proc:none', '-encoding', 'UTF-8', '-cp', $runtime.ClassPath, '-d', $support) + $sources
    # javac argument files use backslash escapes even inside quoted paths.
    [IO.File]::WriteAllLines($compilerArgs, [string[]]($argsToCompile | ForEach-Object {
        ConvertTo-WindowsArgument $_.Replace('\', '/')
    }), $utf8)
    $compileStart = [Diagnostics.ProcessStartInfo]::new($javac)
    $compileStart.UseShellExecute = $false
    $compileStart.WorkingDirectory = $stage.Root
    $compileStart.Arguments = ConvertTo-WindowsArgument "@$compilerArgs"
    $compileStart.RedirectStandardInput = $true
    $compileStart.RedirectStandardOutput = $true
    $compileStart.RedirectStandardError = $true
    foreach ($name in @('JDK_JAVA_OPTIONS', 'JDK_JAVAC_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS')) {
        $compileStart.EnvironmentVariables.Remove($name)
    }
    $compiler = Start-IsolatedProcess $stage $compileStart
    $compiler.Process.StandardInput.Close()
    if (!$compiler.Process.WaitForExit(60000)) { throw 'Smoke fixture compilation timed out' }
    if ($compiler.Process.ExitCode -ne 0) {
        throw "Smoke fixture compilation failed (exit $($compiler.Process.ExitCode)): $($compiler.Error.GetAwaiter().GetResult())"
    }

    $removed = 0
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $support $package) -File -Filter '*.class') {
        if (($file.BaseName -split '\$', 2)[0] -cin $compileOnly) {
            Remove-Item -LiteralPath $file.FullName -ErrorAction Stop
            $removed++
        }
    }
    $supportFiles = @(Get-ChildItem -LiteralPath $support -Recurse -Force -File)
    foreach ($file in $supportFiles) {
        $relative = $file.FullName.Substring($support.Length + 1)
        if ($productionPaths.ContainsKey($relative)) { throw "Smoke fixture would shadow a production path: $relative" }
    }

    # Resolve-ProductionArtifact supplied the production classes and ordered JARs.
    # Keep production first and insert only disposable support before the JARs.
    $fixtureClasspath = (@($productionClasses, $support) + $entries[1..($entries.Length - 1)]) -join ';'
    $build = [pscustomobject]@{ JavaExe = $java; ClassPath = $fixtureClasspath; StandaloneJarIndex = 2 }
    $fixtureClass = 'net.rptools.maptool.headless.IsolatedGameplayIpc'
    $launch = New-IsolatedJavaLaunch $build $stage 'rehearsal' $fixtureClass @()
    $launch.Start.Arguments = '-Dmaptool.mcpObserver=true -Xlog:class+load=info:file=class-origins.log ' + $launch.Start.Arguments
    $child = Start-IsolatedProcess $stage $launch.Start
    $childId = $child.Process.Id
    Write-Host "Smoke fixture Java PID $childId (parent PowerShell PID $PID, offline guard enabled)"
    Write-Host "Production artifact $($runtime.Root)"
    Write-Host "Fixture support $($sources.Count) Java units, $($supportFiles.Count) support files, $removed compile-only classes removed, zero production overlaps"

    $mapId = 'A0000000000000000000000000000002'
    $campaignId = 'A0000000000000000000000000000001'
    $expectedTokens = [ordered]@{
        'A0000000000000000000000000000003' = 'Synthetic first'
        'A0000000000000000000000000000004' = 'Synthetic second'
    }
    $requests = @(@{ id = 'list'; operation = 'list_tokens'; parameters = @{ mapId = $mapId } })
    foreach ($tokenId in $expectedTokens.Keys) {
        $requests += @{ id = "detail-$tokenId"; operation = 'get_token_details'; parameters = @{ mapId = $mapId; tokenId = $tokenId } }
    }
    $requests += @{ id = 'shutdown'; operation = 'shutdown'; parameters = @{} }
    foreach ($request in $requests) { $child.Process.StandardInput.WriteLine(($request | ConvertTo-Json -Compress)) }
    # EOF also stops the adapter. Leave stdin open until explicit shutdown exits.
    $child.Process.StandardInput.Flush()
    if (!$child.Process.WaitForExit(45000)) { throw "Smoke fixture Java PID $childId timed out waiting for shutdown" }
    if ($child.Process.ExitCode -ne 0) {
        throw "Smoke fixture failed (Java exit $($child.Process.ExitCode)): $($child.Error.GetAwaiter().GetResult())"
    }

    $lines = @($child.Output.GetAwaiter().GetResult() -split '\r?\n' | Where-Object { $_ })
    $messages = @($lines | ForEach-Object { ConvertFrom-Json -InputObject $_ })
    if (@($messages | Where-Object event -CEQ 'ready').Count -ne 1 -or
        @($messages | Where-Object event -CIn @('runtime_error', 'connection_lost')).Count) {
        throw 'Smoke fixture did not report a clean readiness event'
    }
    $responses = @($messages | Where-Object { $_.PSObject.Properties['id'] })
    if ($responses.Count -ne $requests.Count) { throw 'Unexpected number of JSON-lines responses' }
    for ($i = 0; $i -lt $requests.Count; $i++) {
        if ($responses[$i].id -cne $requests[$i].id -or $responses[$i].success -isnot [bool] -or !$responses[$i].success) {
            throw "Unexpected response for $($requests[$i].id)"
        }
    }
    $tokens = @($responses[0].result)
    if ($tokens.Count -ne $expectedTokens.Count) { throw 'Unexpected token list size' }
    $index = 1
    foreach ($tokenId in $expectedTokens.Keys) {
        $name = $expectedTokens[$tokenId]
        $listed = @($tokens | Where-Object id -CEQ $tokenId)
        $detail = $responses[$index++].result
        if ($listed.Count -ne 1 -or $listed[0].name -cne $name -or $listed[0].tokenType -cne 'NPC' -or
            $detail.tokenId -cne $tokenId -or $detail.name -cne $name -or $detail.tokenType -cne 'NPC' -or
            $detail.mapId -cne $mapId -or $detail.campaignId -cne $campaignId) {
            throw "Unexpected token list or detail result for $tokenId"
        }
    }
    if ($responses[-1].result.accepted -isnot [bool] -or !$responses[-1].result.accepted) {
        throw 'The adapter did not acknowledge shutdown'
    }

    $expectedOrigins = @{
        'net.rptools.maptool.headless.NativeAdapter' = $productionClasses
        'net.rptools.maptool.client.MapTool' = $productionClasses
        'net.rptools.maptool.client.MapToolClient' = $productionClasses
        $fixtureClass = $support
        'net.rptools.maptool.headless.IsolatedNetworkGuard' = $support
    }
    $allowedOrigins = @{}
    $javaClasspath = $launch.JavaArguments[[Array]::IndexOf($launch.JavaArguments, '-cp') + 1]
    foreach ($entry in $javaClasspath.Split(';')) { $allowedOrigins.Add([IO.Path]::GetFullPath($entry), $true) }
    $seenOrigins = @{}
    foreach ($line in Get-Content -LiteralPath (Join-Path $stage.Root 'class-origins.log')) {
        if ($line -cmatch '\[class,load\] (\S+) source: (file:/.*)$') {
            $className = $Matches[1]
            $origin = [IO.Path]::GetFullPath(([uri]$Matches[2]).LocalPath.TrimEnd('\', '/'))
            if (!$allowedOrigins.ContainsKey($origin)) { throw "Unexpected filesystem class origin for $className at $origin" }
            if ($expectedOrigins.ContainsKey($className)) {
                if ($origin -ine $expectedOrigins[$className]) { throw "Wrong class origin for $className at $origin" }
                $seenOrigins[$className] = $origin
            }
        }
    }
    foreach ($className in ($expectedOrigins.Keys | Sort-Object)) {
        if (!$seenOrigins.ContainsKey($className)) { throw "Missing class origin for $className" }
        Write-Host "$className loaded from $($seenOrigins[$className])"
    }
    $lines | Write-Output
    Write-Host "Smoke fixture Java PID $childId exited 0 after acknowledging shutdown"
} finally {
    try {
        foreach ($process in @($child, $compiler)) {
            if ($process) {
                Stop-IsolatedChild $process $false
                if ([object]::ReferenceEquals($stage.ActiveProcess, $process.Process)) { $stage.ActiveProcess = $null }
                $process.Process.Dispose()
            }
        }
        if ($stage.ActiveProcess -and !$stage.ActiveProcess.HasExited) {
            throw "Retaining $($stage.Root) because owned process exit could not be verified"
        }
        Remove-IsolatedCampaignStage $stage.Root $stage.Parent
        if (Test-Path -LiteralPath $stage.Root) { throw "Smoke fixture cleanup failed at $($stage.Root)" }
        Write-Host "Removed disposable smoke fixture and session $($stage.Root)"
    } finally {
        if ((Get-FileHash -LiteralPath $manifestPath).Hash -cne $manifestHash -or
            (Get-ProductionTreeHash $productionClasses) -cne $runtime.Manifest.classesSha256) {
            throw 'The production manifest or class tree changed during the smoke test'
        }
        foreach ($file in $productionFiles) {
            if ($file.Extension -ceq '.class' -and ([Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($file.FullName))).Contains('OfflineGameplayScope')) {
                throw "Restricted gameplay hook found in $($file.FullName)"
            }
        }
        Write-Host "Verified manifest SHA-256 $manifestHash"
        Write-Host "Verified $(@($productionFiles | Where-Object Extension -CEQ '.class').Count) unchanged production classes and class tree SHA-256 $($runtime.Manifest.classesSha256)"
    }
}
