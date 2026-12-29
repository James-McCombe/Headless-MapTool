# SPDX-License-Identifier: AGPL-3.0-or-later
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $PackageDirectory,
    [Parameter(Mandatory)] [string] $StandaloneJar,
    [Parameter(Mandatory)] [string] $ScratchParent,
    [Parameter(Mandatory)] [string] $SchemaPowerShell
)
$ErrorActionPreference = 'Stop'
$version = '0.1.0-dev.1'
$sha = 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072'
$lock = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
$asset = '23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9'
$selection = @{ Version = $version; PackageSha256 = $sha; LockId = $lock }
$installer = Join-Path $PSScriptRoot 'Install-HeadlessPackage.ps1'
$source = (Resolve-Path -LiteralPath $PackageDirectory).Path
$jar = (Resolve-Path -LiteralPath $StandaloneJar).Path
$parent = (Resolve-Path -LiteralPath $ScratchParent).Path
if ([IO.Path]::GetPathRoot($parent) -ine [IO.Path]::GetPathRoot($jar)) {
    throw 'Scratch parent must be on the same volume as the standalone JAR for disposable hard links.'
}
$scratch = Join-Path $parent ('headless-install-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $scratch
$jobs = @()

function Assert-Rejected([scriptblock] $Action, [string] $Message) {
    try { $null = & $Action }
    catch {
        if ($_.Exception.Message -notlike "*$Message*") { throw }
        return
    }
    throw "Expected rejection: $Message"
}
function New-TestRoot([string] $Name) {
    $root = Join-Path $scratch $Name
    $assets = Join-Path $root "maptool/1.18.9/assets/$asset"
    $null = New-Item -ItemType Directory -Path $assets, (Join-Path $root "maptool/1.18.9/dependencies/$lock/companions") -Force
    $null = New-Item -ItemType HardLink -Path (Join-Path $assets 'MapTool-1.18.9.jar') -Target $jar
    $root
}
function Assert-NoStage([string] $Root) {
    if (Get-ChildItem -LiteralPath (Join-Path $Root "headless/$version") -Filter '.promote-*' -Force) {
        throw 'Leftover promotion stage.'
    }
}
try {
    $root = New-TestRoot 'first'
    $result = & $installer @selection -InstallationRoot $root -PackageDirectory $source
    if ($result.Outcome -cne 'promoted' -or $result.CompanionCount -ne 0 -or
        $result.StandaloneSha256 -cne $asset -or $result.ClassPath.Split(';').Count -ne 2) {
        throw 'Wrong promotion result or dependency inventory.'
    }
    if ($null -ne ([pscustomobject]@{ StandaloneJarIndex = 2 }).Production -or
        (Get-Command Resolve-MapToolDependencies -ErrorAction SilentlyContinue)) {
        throw 'Installer altered caller scope.'
    }
    $schema = Join-Path $PSScriptRoot 'compatibility-index.schema.json'
    $indexArgument = $result.IndexPath.Replace("'", "''")
    $schemaArgument = $schema.Replace("'", "''")
    $schemaCheck = "if (Test-Json -LiteralPath '$indexArgument' -SchemaFile '$schemaArgument' -ErrorAction Stop) { exit 0 }; exit 1"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($schemaCheck))
    & $SchemaPowerShell -NoProfile -NonInteractive -EncodedCommand $encoded
    if ($LASTEXITCODE -ne 0) { throw 'Compatibility index schema validation failed.' }
    $again = & $installer @selection -InstallationRoot $root -PackageDirectory $source
    if ($again.Outcome -cne 'reused' -or $again.CombinationId -cne $result.CombinationId) { throw 'Reuse failed.' }
    Assert-NoStage $root
    Write-Host 'PASS promotion, exact inventory, compatibility schema, caller scope, reuse'

    $tools = New-Item -ItemType Directory -Path (Join-Path $scratch 'tools')
    foreach ($file in @('Install-HeadlessPackage.ps1', 'MapToolDependencies.ps1', 'StandaloneAcquisition.ps1')) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot $file) -Destination $tools.FullName
    }
    $portable = Join-Path $tools.FullName 'Install-HeadlessPackage.ps1'
    $moved = Join-Path $scratch 'relocated'
    [IO.Directory]::Move($root, $moved)
    Push-Location -LiteralPath $moved
    try { $relocated = & $portable @selection -InstallationRoot $moved }
    finally { Pop-Location }
    if ($relocated.Outcome -cne 'resolved' -or $relocated.CombinationId -cne $result.CombinationId -or
        @($relocated.ClassPath.Split(';') | Where-Object { !$_.StartsWith("$moved\", [StringComparison]::OrdinalIgnoreCase) }).Count) {
        throw 'Relocation did not preserve selection under the new root.'
    }
    foreach ($key in $selection.Keys) {
        $wrong = $selection.Clone()
        $wrong[$key] = 'wrong'
        Assert-Rejected { & $portable @wrong -InstallationRoot $moved } 'exact admitted Headless version'
    }
    $index = [IO.File]::ReadAllText($relocated.IndexPath)
    [IO.File]::WriteAllText($relocated.IndexPath, $index.Replace('partially-validated', 'validated'))
    Assert-Rejected { & $portable @selection -InstallationRoot $moved } 'Compatibility index does not match'
    [IO.File]::WriteAllText($relocated.IndexPath, $index)
    $installedJar = Join-Path $relocated.PackageDirectory 'headless-production.jar'
    [IO.File]::WriteAllText($installedJar, 'corrupt test payload')
    Assert-Rejected { & $installer @selection -InstallationRoot $moved -PackageDirectory $source } 'digest mismatch'
    if ([IO.File]::ReadAllText($installedJar) -cne 'corrupt test payload') { throw 'Corrupted installation was overwritten.' }
    Write-Host 'PASS relocation without source or catalog paths, exact selectors, index tampering, corrupt immutable package'

    $partial = New-TestRoot 'partial'
    & {
        function Copy-Item($LiteralPath, $Destination) {
            if ([IO.Path]::GetFileName($Destination) -ceq 'package.json') { throw 'Simulated interrupted copy' }
            Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination
        }
        Assert-Rejected { & $installer @selection -InstallationRoot $partial -PackageDirectory $source } 'Simulated interrupted copy'
    }
    Assert-NoStage $partial
    if (Test-Path -LiteralPath (Join-Path $partial "headless/$version/$sha")) { throw 'Partial package was published.' }
    Write-Host 'PASS incomplete promotion cleanup'

    $race = New-TestRoot 'race'
    $jobs = @(foreach ($number in 1, 2) {
        Start-Job -ArgumentList $installer, $selection, $race, $source, $number -ScriptBlock {
            param($Installer, $Selection, $Root, $Source, $Number)
            $ErrorActionPreference = 'Stop'
            function Copy-Item($LiteralPath, $Destination) {
                if ([IO.Path]::GetFileName($Destination) -ceq 'headless-production.jar') {
                    [IO.File]::WriteAllText((Join-Path $Root "arrived-$Number"), '')
                    $peer = Join-Path $Root "arrived-$(3 - $Number)"
                    $timer = [Diagnostics.Stopwatch]::StartNew()
                    while (!(Test-Path -LiteralPath $peer)) {
                        if ($timer.Elapsed.TotalSeconds -gt 30) { throw 'Concurrent test barrier timed out.' }
                        Start-Sleep -Milliseconds 50
                    }
                }
                Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination
            }
            & $Installer @Selection -InstallationRoot $Root -PackageDirectory $Source
        }
    })
    $null = Wait-Job -Job $jobs -Timeout 100
    $results = @(Receive-Job -Job $jobs)
    if ($results.Count -ne 2 -or (($results.Outcome | Sort-Object) -join ',') -cne 'concurrent-reuse,promoted' -or
        @($results | Where-Object CombinationId -CNE $result.CombinationId).Count) {
        throw 'Concurrent promotion did not produce one verified winner and one verified reuse.'
    }
    Assert-NoStage $race
    Write-Host 'PASS concurrent publish and verified winner reuse'
} finally {
    foreach ($job in $jobs) {
        if ($job.State -eq 'Running') { Stop-Job -Job $job }
        Remove-Job -Job $job
    }
    $owned = Get-Item -LiteralPath $scratch -Force
    if ($owned.FullName -cne $scratch -or $owned.Parent.FullName.TrimEnd('\') -ine $parent.TrimEnd('\') -or
        ($owned.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Unexpected test scratch path.' }
    Remove-Item -LiteralPath $owned.FullName -Recurse -Force
}
