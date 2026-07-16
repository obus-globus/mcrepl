[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25
)

$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'run-local-agent-test.ps1')
& (Join-Path $PSScriptRoot 'run-gate-d-boundary-smoke.ps1') `
    -Java8 $Java8 -Java25 $Java25 -CliJava $CliJava
Write-Host 'PASS: production promotion smoke'
