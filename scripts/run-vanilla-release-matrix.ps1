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
    [switch] $SkipSetup,
    [switch] $Resume
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$output = Join-Path $projectRoot 'build\test-results\vanilla-release-matrix.json'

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
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$resumePass = @{}
if ($Resume -and (Test-Path -LiteralPath $output -PathType Leaf)) {
    $previous = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
    if ([string]$previous.jarSha256 -eq $jarSha256) {
        foreach ($result in @($previous.results | Where-Object status -eq 'PASS')) {
            $resumePass["$($result.profile)|$($result.activation)"] = $result
        }
    }
}

if (-not $SkipSetup) {
    $missingProfiles = @($profiles | Where-Object {
        $profile = $_
        @($Activation | Where-Object {
            -not $resumePass.ContainsKey("$profile|$_")
        }).Count -ne 0
    })
    if ($missingProfiles.Count -ne 0) {
        & $setup -Profile $missingProfiles -Java8 $Java8 -Java17 $Java17 `
            -Java21 $Java21 -Java25 $Java25
    }
}

$results = @()
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $output) | Out-Null
    $temporary = "$output.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        jarSha256 = $jarSha256
        selectedVersionCount = $MinecraftVersion.Count
        activations = @($Activation)
        plannedCaseCount = $MinecraftVersion.Count * $Activation.Count
        results = @($results)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}
foreach ($version in $MinecraftVersion) {
    $java = Resolve-Java $version
    foreach ($mode in $Activation) {
        $profile = "vanilla-$version"
        $key = "$profile|$mode"
        if ($resumePass.ContainsKey($key)) {
            $results += $resumePass[$key]
            Write-Host "RESUME PASS: $profile / $mode"
            Write-MatrixReport $false
            continue
        }
        $started = [DateTime]::UtcNow
        Write-Host "=== $profile / $mode ==="
        try {
            & $runner -Profile $profile -Activation $mode -Java $java -CliJava $CliJava -ExpectServerMain
            $results += [pscustomobject]@{
                minecraftVersion = $version
                profile = $profile
                activation = $mode
                status = 'PASS'
                durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
                error = $null
            }
        } catch {
            Write-Error -ErrorAction Continue "$profile / $mode failed: $($_.Exception.Message)"
            $results += [pscustomobject]@{
                minecraftVersion = $version
                profile = $profile
                activation = $mode
                status = 'FAIL'
                durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
                error = $_.Exception.Message
            }
        }
        Write-MatrixReport $false
    }
}
Write-MatrixReport $true
$results | Format-Table minecraftVersion, activation, status, durationSeconds -AutoSize
$failures = @($results | Where-Object status -eq 'FAIL')
if ($failures.Count -ne 0) {
    throw "$($failures.Count) Vanilla release matrix case(s) failed"
}
Write-Host "PASS: all $($results.Count) Vanilla release/activation cases"
