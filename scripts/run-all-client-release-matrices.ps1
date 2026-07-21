[CmdletBinding()]
param(
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $ForgeJava8 = $Java8,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge')]
    [string[]] $Loader = @('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge'),
    [switch] $SkipSetup,
    [switch] $Resume,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$report = Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json'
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
$expectedCaseCounts = @{}
foreach ($name in $Loader) {
    $targetCount = @($targetMatrix.combinations | Where-Object loader -eq $name).Count
    $activationCount = if ($name -eq 'vanilla') { 2 } else { 5 }
    $expectedCaseCounts[$name] = $targetCount * $activationCount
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
        loaders = @($Loader)
        expectedCaseCount = $expectedCaseCount
        observedCaseCount = @($results | Measure-Object -Property observedCaseCount -Sum).Sum
        results = @($results)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

function Assert-ChildContract([string] $Name, [int] $Expected) {
    $activations = if ($Name -eq 'vanilla') {
        @('agent-only', 'premain-only')
    } else {
        @('agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod')
    }
    $expectedKeys = @($targetMatrix.combinations | Where-Object loader -eq $Name |
        ForEach-Object {
            $target = $_
            $activations | ForEach-Object {
                "$Name|$($target.minecraftVersion)|$([string]$target.loaderVersion)|$_"
            }
        })

    if ($PlanOnly) {
        if ($Name -eq 'vanilla') { return $Expected }
        $path = Join-Path $projectRoot "build\reports\${Name}-client-release-plan.json"
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
            throw "$Name client plan did not write $path"
        }
        $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        if ([int]$document.caseCount -ne $Expected) {
            throw "$Name client plan contains $($document.caseCount) cases; expected $Expected."
        }
        $planCases = @($document.cases)
        $observedKeys = @($planCases | ForEach-Object {
            "$Name|$($_.minecraftVersion)|$([string]$_.loaderVersion)|$($_.activation)"
        })
        $duplicateKeys = @($observedKeys | Group-Object | Where-Object Count -ne 1)
        $differences = @(Compare-Object -ReferenceObject $expectedKeys -DifferenceObject $observedKeys)
        if ($duplicateKeys.Count -ne 0 -or $differences.Count -ne 0) {
            throw "$Name client plan does not match the exact generated release contract."
        }
        return [int]$document.caseCount
    }

    $path = Join-Path $projectRoot "build\test-results\${Name}-client-release-matrix.json"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "$Name client matrix did not write $path"
    }
    $document = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
    $childResults = @($document.results)
    if (-not [bool]$document.complete) { throw "$Name client matrix report is incomplete." }
    if ([string]$document.jarSha256 -ne $jarSha256) {
        throw "$Name client matrix report belongs to a different or unrecorded mcREPL JAR."
    }
    if ($childResults.Count -ne $Expected) {
        throw "$Name client matrix contains $($childResults.Count) results; expected $Expected."
    }
    $failed = @($childResults | Where-Object status -ne 'PASS')
    if ($failed.Count -ne 0) { throw "$Name client matrix contains $($failed.Count) non-PASS result(s)." }

    $observedKeys = @($childResults | ForEach-Object {
        "$Name|$($_.minecraftVersion)|$([string]$_.loaderVersion)|$($_.activation)"
    })
    $duplicateKeys = @($observedKeys | Group-Object | Where-Object Count -ne 1)
    $differences = @(Compare-Object -ReferenceObject $expectedKeys -DifferenceObject $observedKeys)
    if ($duplicateKeys.Count -ne 0 -or $differences.Count -ne 0) {
        $duplicates = @($duplicateKeys | ForEach-Object { "$($_.Name) x$($_.Count)" }) -join ', '
        $differenceText = @($differences | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" }) -join ', '
        throw "$Name client matrix does not match the exact generated release contract; duplicates=[$duplicates], differences=[$differenceText]."
    }
    return $childResults.Count
}

function Read-ChildObservedCount([string] $Name) {
    if ($PlanOnly) {
        if ($Name -eq 'vanilla') { return [int]$expectedCaseCounts[$Name] }
        $plan = Join-Path $projectRoot "build\reports\${Name}-client-release-plan.json"
        if (-not (Test-Path -LiteralPath $plan -PathType Leaf)) { return 0 }
        try { return @((Get-Content -LiteralPath $plan -Raw | ConvertFrom-Json).cases).Count }
        catch { return 0 }
    }
    $path = Join-Path $projectRoot "build\test-results\${Name}-client-release-matrix.json"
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
                if ($PlanOnly) {
                    # Vanilla has no mod activation, so the generated contract is exactly two
                    # activation cases for every stable release in the target matrix.
                    $count = @($targetMatrix.combinations | Where-Object loader -eq 'vanilla').Count
                    Write-Host "VANILLA CLIENT PLAN: targets=$count cases=$($count * 2)"
                } else {
                    & (Join-Path $PSScriptRoot 'run-vanilla-client-release-matrix.ps1') `
                        -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                        -CliJava $CliJava -SkipSetup:$SkipSetup -Resume:$Resume
                }
            }
            'fabric' {
                & (Join-Path $PSScriptRoot 'run-fabric-client-release-matrix.ps1') `
                    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup:$SkipSetup -Resume:$Resume -PlanOnly:$PlanOnly
            }
            'legacy-fabric' {
                & (Join-Path $PSScriptRoot 'run-legacy-fabric-client-release-matrix.ps1') `
                    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup:$SkipSetup -Resume:$Resume -PlanOnly:$PlanOnly
            }
            'forge' {
                & (Join-Path $PSScriptRoot 'run-forge-client-release-matrix.ps1') `
                    -Loader forge -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                    -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava `
                    -SkipSetup:$SkipSetup -Resume:$Resume -PlanOnly:$PlanOnly
            }
            'neoforge' {
                & (Join-Path $PSScriptRoot 'run-neoforge-client-release-matrix.ps1') `
                    -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25 `
                    -CliJava $CliJava -SkipSetup:$SkipSetup -Resume:$Resume -PlanOnly:$PlanOnly
            }
        }
        $observedCaseCount = Assert-ChildContract $name ([int]$expectedCaseCounts[$name])
    } catch {
        $errorText = $_.Exception.Message
        $observedCaseCount = Read-ChildObservedCount $name
        Write-Error -ErrorAction Continue "$name client matrix failed: $errorText"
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
Write-Host "ALL CLIENT MATRICES: pass=$($results.Count - $failures.Count) fail=$($failures.Count) cases=$(@($results | Measure-Object -Property observedCaseCount -Sum).Sum)/$expectedCaseCount report=$report"
if ($failures.Count -ne 0) { throw "$($failures.Count) client loader matrix/matrices failed." }
