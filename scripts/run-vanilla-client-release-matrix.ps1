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
$report = Join-Path $projectRoot 'build\test-results\vanilla-client-release-matrix.json'
if ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) {
    $manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    $MinecraftVersion = @()
    foreach ($entry in $manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $MinecraftVersion += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($MinecraftVersion.Count -eq 0 -or $MinecraftVersion[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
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
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        selectedVersionCount = $MinecraftVersion.Count
        activations = @($Activation)
        results = $results
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

foreach ($version in $MinecraftVersion) {
    $provisionError = $null
    if (-not $SkipSetup) {
        try {
            & (Join-Path $PSScriptRoot 'setup-vanilla-client.ps1') -Version $version -IncludeAssets
        } catch {
            $provisionError = $_.Exception.Message
            Write-Error -ErrorAction Continue "vanilla-client-$version provisioning failed: $provisionError"
        }
    }
    foreach ($mode in $Activation) {
        $started = [DateTime]::UtcNow
        $errorText = $provisionError
        if ($null -eq $errorText) {
            try {
                & (Join-Path $PSScriptRoot 'run-vanilla-client-hook-test.ps1') `
                    -Version $version -Java (Select-Java $version) -CliJava $CliJava -Activation $mode
            } catch {
                $errorText = $_.Exception.Message
                Write-Error -ErrorAction Continue `
                    "vanilla-client-$version / $mode failed: $errorText"
            }
        }
        $results += [ordered]@{
            minecraftVersion = $version
            activation = $mode
            status = if ($null -eq $errorText) { 'PASS' } else { 'FAIL' }
            durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
            error = $errorText
        }
        Write-MatrixReport $false
    }
}
Write-MatrixReport $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "VANILLA CLIENT MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$report"
if ($failures.Count -ne 0) {
    throw "$($failures.Count) Vanilla client release/activation case(s) failed."
}
