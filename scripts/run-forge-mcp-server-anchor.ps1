[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $OnlyProfile
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$matrix = @(
    [ordered]@{
        Profile = 'forge-1.7.10'; Version = '1.7.10'; Java = $Java8; Namespace = 'mcp'
        Source = 'McpServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-1.8.9'; Version = '1.8.9'; Java = $Java8; Namespace = 'mcp'
        Source = 'Mcp189ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-1.12.2'; Version = '1.12.2'; Java = $Java8; Namespace = 'mcp'
        Source = 'Mcp1122ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-1.13.2'; Version = '1.13.2'; Java = $Java8; Namespace = 'mcp'
        Source = 'Mcp1132ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-1.16.5'; Version = '1.16.5'; Java = $Java8; Namespace = 'mcp'
        Source = 'Mcp1165ServerSnippet.java'; Result = 'mcp;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-1.20.1'; Version = '1.20.1'; Java = $Java17; Namespace = 'mojmap'
        Source = 'MojmapForge1201ServerSnippet.java'; Result = 'mojmap;floor=3;mode=server-main'
    },
    [ordered]@{
        Profile = 'forge-26.2'; Version = '26.2'; Java = $Java25; Namespace = 'mojmap'
        Source = 'MojmapForge262ServerSnippet.java'; Result = 'mojmap;floor=3;mode=server-main'
    }
)

if ($OnlyProfile) {
    $unknown = @($OnlyProfile | Where-Object { $_ -notin $matrix.Profile })
    if ($unknown) { throw "Unknown Forge matrix profile(s): $($unknown -join ', ')" }
    $matrix = @($matrix | Where-Object { $_.Profile -in $OnlyProfile })
}

foreach ($profile in $matrix) {
    $source = Join-Path $projectRoot ('src\testMappedSource\java\spike\' + $profile.Source)
    & (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') `
        -Profile $profile.Profile -Activation agent-only -Java $profile.Java -CliJava $Java25 `
        -ExpectServerMain -MappedSource $source -MappedSourceNamespace $profile.Namespace `
        -MappedMinecraftVersion $profile.Version -MappedExpectedResult $profile.Result `
        -MappedVerifyOffline
}

Write-Host "PASS: Forge mapped-source server anchors: $($matrix.Profile -join ', ')"
