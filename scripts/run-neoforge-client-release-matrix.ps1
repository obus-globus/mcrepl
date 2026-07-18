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

& (Join-Path $PSScriptRoot 'run-forge-client-release-matrix.ps1') -Loader neoforge `
    -MinecraftVersion $MinecraftVersion -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 `
    -Java25 $Java25 -CliJava $CliJava -Activation $Activation -SkipSetup:$SkipSetup `
    -Resume:$Resume -PlanOnly:$PlanOnly
