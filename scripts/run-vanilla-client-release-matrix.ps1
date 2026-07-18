[CmdletBinding()]
param(
    [string[]] $MinecraftVersion,
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('agent-only', 'premain-only')]
    [string[]] $Activation = @('agent-only', 'premain-only'),
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) {
    $manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    $MinecraftVersion = @()
    foreach ($entry in $manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $MinecraftVersion += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
}

function Select-Java([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = if ($parts.Count -gt 1) { [int]$parts[1] } else { 0 }
    $patch = if ($parts.Count -gt 2) { [int]$parts[2] } else { 0 }
    if ($minor -gt 21 -or ($minor -eq 21) -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

$results = @()
foreach ($version in $MinecraftVersion) {
    if (-not $SkipSetup) {
        & (Join-Path $PSScriptRoot 'setup-vanilla-client.ps1') -Version $version -IncludeAssets
    }
    foreach ($mode in $Activation) {
        $started = [DateTime]::UtcNow
        & (Join-Path $PSScriptRoot 'run-vanilla-client-hook-test.ps1') `
            -Version $version -Java (Select-Java $version) -CliJava $CliJava -Activation $mode
        $results += [ordered]@{
            minecraftVersion = $version
            activation = $mode
            status = 'passed'
            durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        }
    }
}
$report = Join-Path $projectRoot 'build\test-results\vanilla-client-release-matrix.json'
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
[ordered]@{ schema = 1; results = $results } | ConvertTo-Json -Depth 5 |
    Set-Content -LiteralPath $report -Encoding UTF8
Write-Host "PASS: $($results.Count) Vanilla client release/activation case(s); REPORT: $report"
