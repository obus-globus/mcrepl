[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\McpServerSnippet.java'

& (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') `
    -Profile forge-1.7.10 -Activation agent-only -Java $Java8 -CliJava $Java25 `
    -ExpectServerMain -MappedSource $source -MappedSourceNamespace mcp `
    -MappedMinecraftVersion 1.7.10 -MappedExpectedResult 'mcp;floor=3;mode=server-main' `
    -MappedVerifyOffline

Write-Host 'PASS: Forge 1.7.10 MCP/SRG mapped-source server anchor'
