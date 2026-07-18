[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $MinecraftVersion,
    [ValidateSet('mod-then-agent', 'mod-only', 'agent-only', 'premain-only', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'mod-then-agent', 'mod-only', 'agent-only', 'premain-only', 'premain-plus-mod'
    ),
    [switch] $SkipSetup,
    [switch] $SkipTargetRefresh
)

$ErrorActionPreference = 'Stop'
$arguments = @{
    Loader = @('legacy-fabric')
    Activation = $Activation
    Java8 = $Java8
    Java17 = $Java25
    Java21 = $Java25
    Java25 = $Java25
    SkipSetup = $SkipSetup
    SkipTargetRefresh = $SkipTargetRefresh
}
if ($null -ne $MinecraftVersion -and $MinecraftVersion.Count -ne 0) {
    $arguments.MinecraftVersion = $MinecraftVersion
}
& (Join-Path $PSScriptRoot 'run-loader-release-matrix.ps1') @arguments
