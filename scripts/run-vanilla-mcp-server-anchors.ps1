[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $OnlyProfile
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$matrix = @(
    [ordered]@{
        Profile = 'vanilla-1.7.10'; Version = '1.7.10'
        Source = 'McpServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'vanilla-1.8.9'; Version = '1.8.9'
        Source = 'Mcp189ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'vanilla-1.12.2'; Version = '1.12.2'
        Source = 'Mcp1122ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'vanilla-1.13.2'; Version = '1.13.2'
        Source = 'Mcp1132ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    }
)

if ($OnlyProfile) {
    $unknown = @($OnlyProfile | Where-Object { $_ -notin $matrix.Profile })
    if ($unknown) { throw "Unknown Vanilla MCP matrix profile(s): $($unknown -join ', ')" }
    $matrix = @($matrix | Where-Object { $_.Profile -in $OnlyProfile })
}

foreach ($profile in $matrix) {
    $source = Join-Path $projectRoot ('src\testMappedSource\java\spike\' + $profile.Source)
    & (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') `
        -Profile $profile.Profile -Activation agent-only -Java $Java8 -CliJava $Java25 `
        -ExpectServerMain -MappedSource $source -MappedSourceNamespace mcp `
        -MappedMinecraftVersion $profile.Version -MappedExpectedResult $profile.Result `
        -MappedVerifyOffline
}

Write-Host "PASS: Vanilla MCP mapped-source server anchors: $($matrix.Profile -join ', ')"
