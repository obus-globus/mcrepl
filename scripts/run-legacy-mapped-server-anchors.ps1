[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [ValidateSet('legacy-fabric-1.7.10', 'legacy-fabric-1.12.2')]
    [string[]] $Profile = @('legacy-fabric-1.7.10', 'legacy-fabric-1.12.2')
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\LegacyYarnServerSnippet.java'

foreach ($profileName in $Profile) {
    $version = $profileName.Substring('legacy-fabric-'.Length)
    Write-Host "=== $profileName / pinned Legacy Yarn ==="
    & $serverTest -Profile $profileName -Activation agent-only -Java $Java8 -CliJava $Java25 `
        -ExpectServerMain -MappedSource $source -MappedSourceNamespace yarn `
        -MappedMinecraftVersion $version -MappedExpectedResult 'legacy-yarn;floor=3;mode=server-main' `
        -MappedVerifyOffline
}

Write-Host "PASS: $($Profile.Count) Legacy Fabric mapped-source server anchor(s)"
