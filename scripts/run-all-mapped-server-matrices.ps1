[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [string] $ForgeJava8 = $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [ValidateSet('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge')]
    [string[]] $Loader = @('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge'),
    [switch] $SkipSetup,
    [switch] $Resume
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$report = Join-Path $projectRoot 'build\test-results\all-mapped-server-matrices.json'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$targetMatrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$expectedCaseCounts = @{}
foreach ($name in $Loader) {
    $expectedCaseCounts[$name] = @(
        $targetMatrix.combinations | Where-Object loader -eq $name).Count
}
$expectedCaseCount = @($expectedCaseCounts.Values | Measure-Object -Sum).Sum

if (-not $SkipSetup) {
    & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') `
        -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
}

$results = @()
function Write-Aggregate([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        jarSha256 = $jarSha256
        loaders = @($Loader)
        expectedCaseCount = $expectedCaseCount
        observedCaseCount = @($results | Measure-Object -Property observedCaseCount -Sum).Sum
        results = @($results)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

function Assert-ChildContract([string] $Name, [int] $Expected) {
    $path = Join-Path $projectRoot "build\test-results\${Name}-mapped-server-matrix.json"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "$Name mapped server matrix did not write $path"
    }
    $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
    $childResults = @($document.results)
    if (-not [bool]$document.complete) { throw "$Name mapped server matrix report is incomplete." }
    if ([string]$document.jarSha256 -ne $jarSha256) {
        throw "$Name mapped server matrix report belongs to a different or unrecorded mcREPL JAR."
    }
    if ($childResults.Count -ne $Expected) {
        throw "$Name mapped server matrix contains $($childResults.Count) results; expected $Expected."
    }
    $failed = @($childResults | Where-Object status -ne 'PASS')
    if ($failed.Count -ne 0) {
        throw "$Name mapped server matrix contains $($failed.Count) non-PASS result(s)."
    }

    $expectedKeys = @($targetMatrix.combinations | Where-Object loader -eq $Name |
        ForEach-Object { "$Name|$($_.minecraftVersion)|$([string]$_.loaderVersion)" })
    $observedKeys = @($childResults | ForEach-Object {
        "$Name|$($_.minecraftVersion)|$([string]$_.loaderVersion)"
    })
    $duplicateKeys = @($observedKeys | Group-Object | Where-Object Count -ne 1)
    $differences = @(Compare-Object -ReferenceObject $expectedKeys -DifferenceObject $observedKeys)
    if ($duplicateKeys.Count -ne 0 -or $differences.Count -ne 0) {
        $duplicates = @($duplicateKeys | ForEach-Object { "$($_.Name) x$($_.Count)" }) -join ', '
        $differenceText = @($differences | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" }) -join ', '
        throw "$Name mapped server matrix does not match the exact generated release contract; duplicates=[$duplicates], differences=[$differenceText]."
    }
    return $childResults.Count
}

function Read-ChildObservedCount([string] $Name) {
    $path = Join-Path $projectRoot "build\test-results\${Name}-mapped-server-matrix.json"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return 0 }
    try {
        $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        if ([string]$document.jarSha256 -ne $jarSha256) { return 0 }
        return @($document.results).Count
    } catch { return 0 }
}

foreach ($name in $Loader) {
    $started = [DateTime]::UtcNow
    $errorText = $null
    $observedCaseCount = 0
    try {
        switch ($name) {
            'vanilla' {
                & (Join-Path $PSScriptRoot 'run-vanilla-mapped-server-matrix.ps1') `
                    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup -Resume:$Resume
            }
            'fabric' {
                & (Join-Path $PSScriptRoot 'run-fabric-mapped-server-matrix.ps1') `
                    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup -Resume:$Resume
            }
            'legacy-fabric' {
                & (Join-Path $PSScriptRoot 'run-legacy-mapped-server-matrix.ps1') `
                    -Java8 $Java8 -Java25 $Java25 -CliJava $CliJava -SkipSetup -Resume:$Resume
            }
            'forge' {
                & (Join-Path $PSScriptRoot 'run-forge-mapped-server-matrix.ps1') `
                    -Java8 $ForgeJava8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup -Resume:$Resume
            }
            'neoforge' {
                & (Join-Path $PSScriptRoot 'run-neoforge-mapped-server-matrix.ps1') `
                    -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup -Resume:$Resume
            }
        }
        $observedCaseCount = Assert-ChildContract $name ([int]$expectedCaseCounts[$name])
    } catch {
        $errorText = $_.Exception.Message
        $observedCaseCount = Read-ChildObservedCount $name
        Write-Error -ErrorAction Continue "$name mapped matrix failed: $errorText"
    }
    $results += [pscustomobject][ordered]@{
        loader = $name
        status = if ($null -eq $errorText) { 'PASS' } else { 'FAIL' }
        expectedCaseCount = [int]$expectedCaseCounts[$name]
        observedCaseCount = $observedCaseCount
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-Aggregate $false
}

Write-Aggregate $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "ALL MAPPED SERVER MATRICES: pass=$($results.Count - $failures.Count) fail=$($failures.Count) cases=$(@($results | Measure-Object -Property observedCaseCount -Sum).Sum)/$expectedCaseCount report=$report"
if ($failures.Count -ne 0) { throw "$($failures.Count) mapped server loader matrix/matrices failed." }
