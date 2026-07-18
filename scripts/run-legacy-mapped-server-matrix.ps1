[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\LegacyYarnServerSnippet.java'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq 'legacy-fabric' -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No generated Legacy Fabric targets match the requested versions.' }

$profiles = @($targets | ForEach-Object { "legacy-fabric-$($_.minecraftVersion)" })
if (-not $SkipSetup) {
    & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profiles -Java8 $Java8
}

$results = @()
foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profileName = "legacy-fabric-$version"
    $started = [DateTime]::UtcNow
    Write-Host "=== $profileName / pinned Legacy Yarn ==="
    try {
        & $serverTest -Profile $profileName -Activation agent-only -Java $Java8 -CliJava $Java25 `
            -ExpectServerMain -MappedSource $source -MappedSourceNamespace yarn `
            -MappedMinecraftVersion $version `
            -MappedExpectedResult 'legacy-yarn;floor=3;mode=server-main' -MappedVerifyOffline
        $status = 'PASS'
        $errorText = $null
    } catch {
        Write-Error -ErrorAction Continue "$profileName failed: $($_.Exception.Message)"
        $status = 'FAIL'
        $errorText = $_.Exception.Message
    }
    $results += [pscustomobject][ordered]@{
        profile = $profileName
        minecraftVersion = $version
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
}

$output = Join-Path $projectRoot 'build\test-results\legacy-fabric-mapped-server-matrix.json'
[ordered]@{
    schema = 1
    generatedLegacyFabricTargetCount = @(
        $matrix.combinations | Where-Object loader -eq 'legacy-fabric').Count
    selectedTargetCount = $targets.Count
    results = $results
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $output -Encoding UTF8
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "LEGACY FABRIC MAPPED MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Legacy Fabric mapped-source target(s) failed." }
