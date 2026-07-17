[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$profiles = @(
    [ordered]@{ Profile = 'forge-1.7.10'; Version = '1.7.10'; Source = 'McpServerSnippet.java' },
    [ordered]@{ Profile = 'forge-1.8.9'; Version = '1.8.9'; Source = 'Mcp189ServerSnippet.java' },
    [ordered]@{ Profile = 'forge-1.12.2'; Version = '1.12.2'; Source = 'Mcp1122ServerSnippet.java' }
)

foreach ($profile in $profiles) {
    $source = Join-Path $projectRoot ('src\testMappedSource\java\spike\' + $profile.Source)
    & (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') `
        -Profile $profile.Profile -Activation agent-only -Java $Java8 -CliJava $Java25 `
        -ExpectServerMain -MappedSource $source -MappedSourceNamespace mcp `
        -MappedMinecraftVersion $profile.Version -MappedExpectedResult 'mcp;floor=3;mode=server-main' `
        -MappedVerifyOffline
}

Write-Host 'PASS: Forge 1.7.10, 1.8.9, and 1.12.2 MCP/SRG mapped-source server anchors'
