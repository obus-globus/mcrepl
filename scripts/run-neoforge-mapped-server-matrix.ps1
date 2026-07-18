[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapServerSnippet.java'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq 'neoforge' -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No generated NeoForge targets match the requested versions.' }
$output = Join-Path $projectRoot 'build\test-results\neoforge-mapped-server-matrix.json'

function Resolve-MinecraftJava([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    return $Java17
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $targets) {
        $profile = "neoforge-$($target.minecraftVersion)"
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profile `
                -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
        } catch {
            $provisionErrors[$profile] = $_.Exception.Message
            Write-Error -ErrorAction Continue "$profile provisioning failed: $($_.Exception.Message)"
        }
    }
}

$results = @()
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $output) | Out-Null
    $temporary = "$output.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        generatedNeoForgeTargetCount = @(
            $matrix.combinations | Where-Object loader -eq 'neoforge').Count
        selectedTargetCount = $targets.Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profile = "neoforge-$version"
    $started = [DateTime]::UtcNow
    Write-Host "=== $profile / NeoForge $($target.loaderVersion) / Mojmap ==="
    if ($provisionErrors.ContainsKey($profile)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profile])"
    } else { try {
        & $serverTest -Profile $profile -Activation agent-only `
            -Java (Resolve-MinecraftJava $version) -CliJava $CliJava -ExpectServerMain `
            -MappedSource $source -MappedSourceNamespace mojmap `
            -MappedMinecraftVersion $version `
            -MappedExpectedResult 'mojmap=current-version-present;mode=server-main' `
            -MappedVerifyOffline
        $status = 'PASS'
        $errorText = $null
    } catch {
        Write-Error -ErrorAction Continue "$profile failed: $($_.Exception.Message)"
        $status = 'FAIL'
        $errorText = $_.Exception.Message
    } }
    $results += [pscustomobject][ordered]@{
        profile = $profile
        minecraftVersion = $version
        loaderVersion = [string]$target.loaderVersion
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-MatrixReport $false
}

Write-MatrixReport $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "NEOFORGE MAPPED MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) NeoForge mapped-source target(s) failed." }
