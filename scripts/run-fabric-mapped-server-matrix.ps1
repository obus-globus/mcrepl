[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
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
$mojmapSource = Join-Path $projectRoot 'src\testMappedSource\java\fixture\MojmapServerSnippet.java'
$yarnSource = Join-Path $projectRoot 'src\testMappedSource\java\fixture\YarnMathServerSnippet.java'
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
$output = Join-Path $projectRoot 'build\test-results\fabric-mapped-server-matrix.json'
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

function Resolve-MinecraftJava([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $targets) {
        $profile = "fabric-$($target.minecraftVersion)"
        if ($resumePass.ContainsKey("$profile|$($target.loaderVersion)")) { continue }
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profile `
                -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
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
        generatedFabricTargetCount = @(
            $matrix.combinations | Where-Object loader -eq 'fabric').Count
        selectedTargetCount = $targets.Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profile = "fabric-$version"
    $resumeKey = "$profile|$($target.loaderVersion)"
    if ($resumePass.ContainsKey($resumeKey)) {
        $results += $resumePass[$resumeKey]
        Write-Host "RESUME PASS: $profile"
        Write-MatrixReport $false
        continue
    }
    $sourceNamespace = if ($version -in @('1.14', '1.14.1', '1.14.2', '1.14.3')) {
        'yarn'
    } else { 'mojmap' }
    $source = if ($sourceNamespace -eq 'yarn') { $yarnSource } else { $mojmapSource }
    $expected = if ($sourceNamespace -eq 'yarn') {
        'yarn;floor=3;mode=server-main'
    } else { 'mojmap=current-version-present;mode=server-main' }
    $started = [DateTime]::UtcNow
    Write-Host "=== $profile / $sourceNamespace ==="
    if ($provisionErrors.ContainsKey($profile)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profile])"
    } else { try {
        & $serverTest -Profile $profile -Activation agent-only `
            -Java (Resolve-MinecraftJava $version) -CliJava $CliJava -ExpectServerMain `
            -MappedSource $source -MappedSourceNamespace $sourceNamespace `
            -MappedMinecraftVersion $version `
            -MappedExpectedResult $expected `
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
        sourceNamespace = $sourceNamespace
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-MatrixReport $false
}

Write-MatrixReport $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "FABRIC MAPPED MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Fabric mapped-source target(s) failed." }
