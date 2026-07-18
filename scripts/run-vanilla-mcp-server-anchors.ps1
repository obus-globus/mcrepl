[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $OnlyProfile
)

$versions = if ($OnlyProfile) {
    @($OnlyProfile | ForEach-Object {
        if ($_ -notmatch '^vanilla-(.+)$') { throw "Invalid Vanilla profile name: $_" }
        $Matches[1]
    })
} else { @() }
Write-Warning 'run-vanilla-mcp-server-anchors.ps1 is deprecated; using the generated Vanilla MCP matrix.'
& (Join-Path $PSScriptRoot 'run-vanilla-mcp-server-matrix.ps1') `
    -Java8 $Java8 -Java25 $Java25 -MinecraftVersion $versions
