[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25
)

$ErrorActionPreference = 'Stop'
$serverMatrix = Join-Path $PSScriptRoot 'run-server-matrix.ps1'
$modOnlyMatrix = Join-Path $PSScriptRoot 'run-mod-only-server-matrix.ps1'
$clientTest = Join-Path $PSScriptRoot 'run-vanilla-client-test.ps1'

& $serverMatrix -SkipSetup -SkipLocalAgent -RetryFailures `
    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
& $modOnlyMatrix -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava
& $clientTest -Activation agent-only -Java $Java25 -CliJava $CliJava
& $clientTest -Activation premain-only -Java $Java25 -CliJava $CliJava
Write-Host 'PASS: complete release evidence suite'
