[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [string] $ForgeJava8 = $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [switch] $SkipSetup,
    [switch] $Resume,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$report = Join-Path $projectRoot 'build\test-results\all-server-release-matrices.json'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$targetMatrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
if (-not $PlanOnly -and -not (Test-Path -LiteralPath $jar -PathType Leaf)) {
    throw "Build mcREPL first: $jar"
}
$jarSha256 = if ($PlanOnly) { $null }
    else { (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash }
$results = @()
$expectedCaseCounts = @{
    loader = @($targetMatrix.combinations | Where-Object loader -ne 'vanilla').Count * 5
    vanilla = @($targetMatrix.combinations | Where-Object loader -eq 'vanilla').Count * 2
}
$expectedCaseCount = @($expectedCaseCounts.Values | Measure-Object -Sum).Sum

function Write-Aggregate([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        planOnly = [bool]$PlanOnly
        jarSha256 = $jarSha256
        expectedCaseCount = $expectedCaseCount
        observedCaseCount = @($results | Measure-Object -Property observedCaseCount -Sum).Sum
        results = @($results)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

function Assert-ChildContract([string] $Lane, [int] $Expected) {
    if ($PlanOnly) {
        if ($Lane -eq 'vanilla') { return $Expected }
        $path = Join-Path $projectRoot 'build\reports\loader-release-plan.json'
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
            throw "Loader server plan did not write $path"
        }
        $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        if ([int]$document.caseCount -ne $Expected) {
            throw "Loader server plan contains $($document.caseCount) cases; expected $Expected."
        }
        return [int]$document.caseCount
    }

    $filename = if ($Lane -eq 'loader') {
        'loader-release-matrix.json'
    } else { 'vanilla-release-matrix.json' }
    $path = Join-Path $projectRoot "build\test-results\$filename"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "$Lane server matrix did not write $path"
    }
    $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
    $childResults = @($document.results)
    if (-not [bool]$document.complete) { throw "$Lane server matrix report is incomplete." }
    if ([string]$document.jarSha256 -ne $jarSha256) {
        throw "$Lane server matrix report belongs to a different or unrecorded mcREPL JAR."
    }
    if ($childResults.Count -ne $Expected) {
        throw "$Lane server matrix contains $($childResults.Count) results; expected $Expected."
    }
    $failed = @($childResults | Where-Object status -ne 'PASS')
    if ($failed.Count -ne 0) { throw "$Lane server matrix contains $($failed.Count) non-PASS result(s)." }
    return $childResults.Count
}

foreach ($lane in @('loader', 'vanilla')) {
    $started = [DateTime]::UtcNow
    $errorText = $null
    $observedCaseCount = 0
    try {
        if ($lane -eq 'loader') {
            & (Join-Path $PSScriptRoot 'run-loader-release-matrix.ps1') `
                -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava `
                -SkipSetup:$SkipSetup -SkipTargetRefresh `
                -Resume:$Resume -PlanOnly:$PlanOnly
        } elseif ($PlanOnly) {
            $count = @($targetMatrix.combinations | Where-Object loader -eq 'vanilla').Count
            Write-Host "VANILLA SERVER PLAN: targets=$count cases=$($count * 2)"
        } else {
            & (Join-Path $PSScriptRoot 'run-vanilla-release-matrix.ps1') `
                -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                -CliJava $CliJava -SkipSetup:$SkipSetup -Resume:$Resume
        }
        $observedCaseCount = Assert-ChildContract $lane ([int]$expectedCaseCounts[$lane])
    } catch {
        $errorText = $_.Exception.Message
        Write-Error -ErrorAction Continue "$lane server release matrix failed: $errorText"
    }
    $results += [pscustomobject][ordered]@{
        lane = $lane
        status = if ($null -eq $errorText) { 'PASS' } else { 'FAIL' }
        expectedCaseCount = [int]$expectedCaseCounts[$lane]
        observedCaseCount = $observedCaseCount
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-Aggregate $false
}

Write-Aggregate $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "ALL SERVER RELEASE MATRICES: pass=$($results.Count - $failures.Count) fail=$($failures.Count) cases=$(@($results | Measure-Object -Property observedCaseCount -Sum).Sum)/$expectedCaseCount report=$report"
if ($failures.Count -ne 0) { throw "$($failures.Count) server release matrix lane(s) failed." }
