[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $MinecraftVersion,
    [ValidateSet('agent-only', 'premain-only')]
    [string[]] $Activation = @('agent-only', 'premain-only'),
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'

function Get-StableMinecraftVersions {
    $manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    $versions = @()
    foreach ($entry in $manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $versions += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($versions.Count -eq 0 -or $versions[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
    }
    return $versions
}

function Resolve-Java([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    if ($parts.Length -lt 2 -or $parts[0] -ne '1') {
        throw "Cannot select a Java runtime for Minecraft $Version"
    }
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

if ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) {
    $MinecraftVersion = @(Get-StableMinecraftVersions)
}
$profiles = @($MinecraftVersion | ForEach-Object { "vanilla-$_" })

if (-not $SkipSetup) {
    & $setup -Profile $profiles -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
}

$results = @()
foreach ($version in $MinecraftVersion) {
    $java = Resolve-Java $version
    foreach ($mode in $Activation) {
        $profile = "vanilla-$version"
        $started = [DateTime]::UtcNow
        Write-Host "=== $profile / $mode ==="
        try {
            & $runner -Profile $profile -Activation $mode -Java $java -CliJava $CliJava -ExpectServerMain
            $results += [pscustomobject]@{
                MinecraftVersion = $version
                Profile = $profile
                Activation = $mode
                Status = 'PASS'
                Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
                Error = $null
            }
        } catch {
            Write-Error -ErrorAction Continue "$profile / $mode failed: $($_.Exception.Message)"
            $results += [pscustomobject]@{
                MinecraftVersion = $version
                Profile = $profile
                Activation = $mode
                Status = 'FAIL'
                Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
                Error = $_.Exception.Message
            }
        }
    }
}

$outputDirectory = Join-Path $projectRoot 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath `
    (Join-Path $outputDirectory 'vanilla-release-matrix.json') -Encoding UTF8
$results | Format-Table MinecraftVersion, Activation, Status, Seconds -AutoSize
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -ne 0) {
    throw "$($failures.Count) Vanilla release matrix case(s) failed"
}
Write-Host "PASS: all $($results.Count) Vanilla release/activation cases"
