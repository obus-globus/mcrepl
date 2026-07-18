[CmdletBinding()]
param(
    [string[]] $MinecraftVersion,
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod'),
    [switch] $SkipSetup,
    [switch] $Resume,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'run-fabric-client-release-matrix.ps1') `
    -Loader legacy-fabric @PSBoundParameters
