[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java,
    [string[]] $RequireCompleteLoader = @(
        'vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge')
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (Test-Path -LiteralPath $Java -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (-not (Test-Path -LiteralPath $Java -PathType Leaf)) { throw "Java executable not found: $Java" }
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}

$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$catalogText = & $Java -jar $jar mappings status --offline
if ($LASTEXITCODE -ne 0) { throw "mappings status failed with exit code $LASTEXITCODE" }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$profileKeys = @{}
foreach ($profile in $catalog.profiles) {
    $loaderVersion = if ([string]::IsNullOrWhiteSpace([string]$profile.loaderVersion)) {
        '*'
    } else { [string]$profile.loaderVersion }
    $profileKeys["$($profile.loader)|$($profile.minecraftVersion)|$loaderVersion"] = $true
}
$dynamicFloors = @{}
foreach ($provider in $catalog.dynamicProviders) {
    if (-not [string]::IsNullOrWhiteSpace([string]$provider.stableReleaseFrom)) {
        $dynamicFloors[[string]$provider.loader] = [version]([string]$provider.stableReleaseFrom)
    }
}

function Test-DynamicCoverage([string] $Loader, [string] $MinecraftVersion) {
    if (-not $dynamicFloors.ContainsKey($Loader)) { return $false }
    try { return [version]$MinecraftVersion -ge $dynamicFloors[$Loader] }
    catch { return $false }
}

$rows = foreach ($loader in @('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge')) {
    $targets = @($matrix.combinations | Where-Object loader -eq $loader)
    $covered = @($targets | Where-Object {
        $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|$($_.loaderVersion)") -or
            $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|*") -or
            (Test-DynamicCoverage $loader ([string]$_.minecraftVersion))
    })
    $pinned = @($targets | Where-Object {
        $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|$($_.loaderVersion)") -or
            $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|*")
    })
    $dynamic = @($targets | Where-Object {
        -not $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|$($_.loaderVersion)") -and
            -not $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|*") -and
            (Test-DynamicCoverage $loader ([string]$_.minecraftVersion))
    })
    $missing = @($targets | Where-Object {
        -not $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|$($_.loaderVersion)") -and
            -not $profileKeys.ContainsKey("$loader|$($_.minecraftVersion)|*") -and
            -not (Test-DynamicCoverage $loader ([string]$_.minecraftVersion))
    } | ForEach-Object {
        [ordered]@{
            minecraftVersion = [string]$_.minecraftVersion
            loaderVersion = if ($null -eq $_.loaderVersion) { $null } else { [string]$_.loaderVersion }
        }
    })
    [pscustomobject][ordered]@{
        loader = $loader
        generatedTargets = $targets.Count
        pinnedTargets = $pinned.Count
        dynamicTargets = $dynamic.Count
        mappedTargets = $covered.Count
        mappingComplete = $targets.Count -eq $covered.Count
        missingVersions = $missing
    }
}

$output = Join-Path $projectRoot 'build\reports\mapping-target-coverage.json'
[ordered]@{
    schema = 1
    generatedCombinationCount = [int]$matrix.combinationCount
    pinnedProfileCount = @($catalog.profiles).Count
    dynamicProviders = @($catalog.dynamicProviders | ForEach-Object loader)
    loaders = $rows
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $output -Encoding UTF8

$failures = @($rows | Where-Object {
    $RequireCompleteLoader -contains $_.loader -and -not $_.mappingComplete
})
$rows | Format-Table loader, generatedTargets, pinnedTargets, dynamicTargets,
    mappedTargets, mappingComplete -AutoSize
Write-Host "MAPPING COVERAGE: report=$output"
if ($failures.Count -ne 0) {
    throw "Required mapping coverage is incomplete for: $($failures.loader -join ', ')"
}
