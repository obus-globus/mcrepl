[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup
)

Write-Warning 'run-legacy-mapped-server-anchors.ps1 is deprecated; the runner now covers the generated release matrix.'
& (Join-Path $PSScriptRoot 'run-legacy-mapped-server-matrix.ps1') @PSBoundParameters
