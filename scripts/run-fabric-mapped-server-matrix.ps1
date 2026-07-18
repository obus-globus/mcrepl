[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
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
    $_.loader -eq 'fabric' -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No generated Fabric targets match the requested versions.' }

function Resolve-MinecraftJava([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

$profiles = @($targets | ForEach-Object { "fabric-$($_.minecraftVersion)" })
if (-not $SkipSetup) {
    & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profiles `
        -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
}

$results = @()
foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profile = "fabric-$version"
    $started = [DateTime]::UtcNow
    Write-Host "=== $profile / Mojmap ==="
    try {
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
    }
    $results += [pscustomobject][ordered]@{
        profile = $profile
        minecraftVersion = $version
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
}

$output = Join-Path $projectRoot 'build\test-results\fabric-mapped-server-matrix.json'
[ordered]@{
    schema = 1
    generatedFabricTargetCount = @($matrix.combinations | Where-Object loader -eq 'fabric').Count
    selectedTargetCount = $targets.Count
    results = $results
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $output -Encoding UTF8
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "FABRIC MAPPED MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Fabric mapped-source target(s) failed." }
