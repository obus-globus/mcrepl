[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup,
    [switch] $Resume
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\fixture\LegacyYarnServerSnippet.java'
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
$output = Join-Path $projectRoot 'build\test-results\legacy-fabric-mapped-server-matrix.json'
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$resumePass = @{}
if ($Resume -and (Test-Path -LiteralPath $output -PathType Leaf)) {
    $previous = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
    if ([string]$previous.jarSha256 -eq $jarSha256) {
        foreach ($result in @($previous.results | Where-Object status -eq 'PASS')) {
            $resumePass["$($result.profile)|$($result.loaderVersion)"] = $result
        }
    }
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $targets) {
        $profile = "legacy-fabric-$($target.minecraftVersion)"
        if ($resumePass.ContainsKey("$profile|$($target.loaderVersion)")) { continue }
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') `
                -Profile $profile -Java8 $Java8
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
        jarSha256 = $jarSha256
        generatedLegacyFabricTargetCount = @(
            $matrix.combinations | Where-Object loader -eq 'legacy-fabric').Count
        selectedTargetCount = $targets.Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profileName = "legacy-fabric-$version"
    $resumeKey = "$profileName|$($target.loaderVersion)"
    if ($resumePass.ContainsKey($resumeKey)) {
        $results += $resumePass[$resumeKey]
        Write-Host "RESUME PASS: $profileName"
        Write-MatrixReport $false
        continue
    }
    $started = [DateTime]::UtcNow
    Write-Host "=== $profileName / pinned Legacy Yarn ==="
    if ($provisionErrors.ContainsKey($profileName)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profileName])"
    } else { try {
        & $serverTest -Profile $profileName -Activation agent-only -Java $Java8 -CliJava $CliJava `
            -ExpectServerMain -MappedSource $source -MappedSourceNamespace yarn `
            -MappedMinecraftVersion $version `
            -MappedExpectedResult 'legacy-yarn;floor=3;mode=server-main' -MappedVerifyOffline
        $status = 'PASS'
        $errorText = $null
    } catch {
        Write-Error -ErrorAction Continue "$profileName failed: $($_.Exception.Message)"
        $status = 'FAIL'
        $errorText = $_.Exception.Message
    } }
    $results += [pscustomobject][ordered]@{
        profile = $profileName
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
Write-Host "LEGACY FABRIC MAPPED MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Legacy Fabric mapped-source target(s) failed." }
