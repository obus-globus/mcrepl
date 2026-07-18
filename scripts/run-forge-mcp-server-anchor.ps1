[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [string] $Java21 = $Java17,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $OnlyProfile
)

$versions = if ($OnlyProfile) {
    @($OnlyProfile | ForEach-Object {
        if ($_ -notmatch '^forge-(.+)$') { throw "Invalid Forge profile name: $_" }
        $Matches[1]
    })
} else { @() }

Write-Warning 'run-forge-mcp-server-anchor.ps1 is deprecated; using the generated Forge mapped matrix.'
& (Join-Path $PSScriptRoot 'run-forge-mapped-server-matrix.ps1') `
    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 -MinecraftVersion $versions
