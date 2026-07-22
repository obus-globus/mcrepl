[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [string] $ForgeJava8 = $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [ValidateSet('mapped-server', 'server-activation', 'client')]
    [string[]] $Lane = @('mapped-server', 'server-activation', 'client'),
    [switch] $SkipSetup,
    [switch] $SkipTargetRefresh,
    [switch] $Resume,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not $SkipTargetRefresh -or -not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
if (-not $PlanOnly -and -not (Test-Path -LiteralPath $jar -PathType Leaf)) {
    throw "Build mcREPL first: $jar"
}
$jarSha256 = if ($PlanOnly) { $null }
    else { (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash }
$jarLock = $null
$artifactError = $null
$vanillaTargets = @($matrix.combinations | Where-Object loader -eq 'vanilla').Count
$loaderTargets = @($matrix.combinations | Where-Object loader -ne 'vanilla').Count
$expectedByLane = @{
    'mapped-server' = [int]$matrix.combinationCount
    'server-activation' = $vanillaTargets * 2 + $loaderTargets * 5
    'client' = $vanillaTargets * 2 + $loaderTargets * 5
}
$expectedCaseCount = @($Lane | ForEach-Object { $expectedByLane[$_] } |
    Measure-Object -Sum).Sum
$report = Join-Path $projectRoot 'build\test-results\full-release-acceptance.json'
$results = @()

function Write-Aggregate([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        planOnly = [bool]$PlanOnly
        jarSha256 = $jarSha256
        artifactStable = ($null -eq $artifactError)
        artifactError = $artifactError
        lanes = @($Lane)
        expectedCaseCount = $expectedCaseCount
        observedCaseCount = @($results | Measure-Object -Property observedCaseCount -Sum).Sum
        results = @($results)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

function Assert-Aggregate(
    [string] $Name,
    [string] $Path,
    [int] $Expected) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "$Name did not write $Path"
    }
    $document = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
    if (-not [bool]$document.complete) { throw "$Name report is incomplete." }
    if ([int]$document.expectedCaseCount -ne $Expected -or
        [int]$document.observedCaseCount -ne $Expected) {
        throw "$Name report contains $($document.observedCaseCount)/$($document.expectedCaseCount) cases; expected $Expected/$Expected."
    }
    if (-not $PlanOnly -and [string]$document.jarSha256 -ne $jarSha256) {
        throw "$Name report belongs to a different or unrecorded mcREPL JAR."
    }
    $failures = @($document.results | Where-Object status -ne 'PASS')
    if ($failures.Count -ne 0) { throw "$Name report contains $($failures.Count) failed lane(s)." }
    return $Expected
}

function Read-AggregateObserved([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return 0 }
    try {
        $document = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
        if (-not $PlanOnly -and [string]$document.jarSha256 -ne $jarSha256) { return 0 }
        return [int]$document.observedCaseCount
    } catch { return 0 }
}

function Add-Result(
    [string] $Name,
    [datetime] $Started,
    [int] $Observed,
    [string] $ErrorText) {
    $passed = [string]::IsNullOrWhiteSpace($ErrorText)
    $script:results += [pscustomobject][ordered]@{
        lane = $Name
        status = if ($passed) { 'PASS' } else { 'FAIL' }
        expectedCaseCount = [int]$expectedByLane[$Name]
        observedCaseCount = $Observed
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $Started).TotalSeconds, 1)
        error = if ($passed) { $null } else { $ErrorText }
    }
    Write-Aggregate $false
}

$clientJob = $null
$clientStarted = $null
$clientLog = Join-Path $projectRoot 'build\test-results\full-client-release-matrices.log'
Write-Aggregate $false
$jarLock = if ($PlanOnly) { $null } else {
    # Keep the tested path readable but not replaceable for this run. On platforms where
    # FileShare does not enforce this, the final digest check still rejects a mixed-artifact run.
    [IO.File]::Open($jar, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
}
try {
    if ($PlanOnly) {
        if ($Lane -contains 'client') {
            $started = [DateTime]::UtcNow
            $errorText = $null
            $observed = 0
            try {
                & (Join-Path $PSScriptRoot 'run-all-client-release-matrices.ps1') `
                    -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                    -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava -PlanOnly
                $observed = Assert-Aggregate 'client plan' `
                    (Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json') `
                    ([int]$expectedByLane.client)
            } catch {
                $errorText = $_.Exception.Message
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json')
            }
            Add-Result 'client' $started $observed $errorText
        }
        if ($Lane -contains 'mapped-server') {
            $started = [DateTime]::UtcNow
            Write-Host "MAPPED SERVER PLAN: targets=$($expectedByLane['mapped-server']) cases=$($expectedByLane['mapped-server'])"
            Add-Result 'mapped-server' $started ([int]$expectedByLane['mapped-server']) $null
        }
        if ($Lane -contains 'server-activation') {
            $started = [DateTime]::UtcNow
            $errorText = $null
            $observed = 0
            try {
                & (Join-Path $PSScriptRoot 'run-all-server-release-matrices.ps1') `
                    -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                    -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava -PlanOnly
                $observed = Assert-Aggregate 'server activation plan' `
                    (Join-Path $projectRoot 'build\test-results\all-server-release-matrices.json') `
                    ([int]$expectedByLane['server-activation'])
            } catch {
                $errorText = $_.Exception.Message
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-server-release-matrices.json')
            }
            Add-Result 'server-activation' $started $observed $errorText
        }
    } else {
        if ($Lane -contains 'client') {
            $clientStarted = [DateTime]::UtcNow
            $clientScript = Join-Path $PSScriptRoot 'run-all-client-release-matrices.ps1'
            $clientJob = Start-Job -Name 'mcrepl-full-client-acceptance' -ScriptBlock {
                param($Script, $Log, $Java8, $ForgeJava8, $Java17, $Java21, $Java25,
                    $CliJava, $SkipSetup, $Resume)
                $ErrorActionPreference = 'Stop'
                try {
                    & $Script -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                        -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava `
                        -SkipSetup:$SkipSetup -Resume:$Resume *>&1 |
                        Out-File -LiteralPath $Log -Encoding utf8
                } catch {
                    $_ | Out-File -LiteralPath $Log -Encoding utf8 -Append
                    throw
                }
            } -ArgumentList $clientScript, $clientLog, $Java8, $ForgeJava8, $Java17,
                $Java21, $Java25, $CliJava, ([bool]$SkipSetup), ([bool]$Resume)
            Write-Host "CLIENT ACCEPTANCE: running concurrently; log=$clientLog"
        }

        if ($Lane -contains 'mapped-server') {
            $started = [DateTime]::UtcNow
            $errorText = $null
            $observed = 0
            try {
                & (Join-Path $PSScriptRoot 'run-all-mapped-server-matrices.ps1') `
                    -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                    -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava `
                    -SkipSetup:$SkipSetup -Resume:$Resume
                $observed = Assert-Aggregate 'mapped server acceptance' `
                    (Join-Path $projectRoot 'build\test-results\all-mapped-server-matrices.json') `
                    ([int]$expectedByLane['mapped-server'])
            } catch {
                $errorText = $_.Exception.Message
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-mapped-server-matrices.json')
            }
            Add-Result 'mapped-server' $started $observed $errorText
        }

        if ($Lane -contains 'server-activation') {
            $started = [DateTime]::UtcNow
            $errorText = $null
            $observed = 0
            try {
                $activationSkipSetup = [bool]$SkipSetup -or ($Lane -contains 'mapped-server')
                & (Join-Path $PSScriptRoot 'run-all-server-release-matrices.ps1') `
                    -Java8 $Java8 -ForgeJava8 $ForgeJava8 -Java17 $Java17 `
                    -Java21 $Java21 -Java25 $Java25 -CliJava $CliJava `
                    -SkipSetup:$activationSkipSetup -Resume:$Resume
                $observed = Assert-Aggregate 'server activation acceptance' `
                    (Join-Path $projectRoot 'build\test-results\all-server-release-matrices.json') `
                    ([int]$expectedByLane['server-activation'])
            } catch {
                $errorText = $_.Exception.Message
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-server-release-matrices.json')
            }
            Add-Result 'server-activation' $started $observed $errorText
        }

        if ($null -ne $clientJob) {
            Wait-Job -Job $clientJob | Out-Null
            [void](Receive-Job -Job $clientJob -ErrorAction SilentlyContinue)
            $errorText = $null
            $observed = 0
            if ($clientJob.State -ne 'Completed') {
                $reason = $clientJob.ChildJobs[0].JobStateInfo.Reason
                $tail = (Get-Content -LiteralPath $clientLog -Tail 80 -ErrorAction SilentlyContinue) -join "`n"
                $errorText = "Client acceptance job $($clientJob.State): $reason`n$tail"
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json')
            } else { try {
                $observed = Assert-Aggregate 'client acceptance' `
                    (Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json') `
                    ([int]$expectedByLane.client)
            } catch {
                $errorText = $_.Exception.Message
                $observed = Read-AggregateObserved `
                    (Join-Path $projectRoot 'build\test-results\all-client-release-matrices.json')
            } }
            Add-Result 'client' $clientStarted $observed $errorText
        }
    }
} finally {
    if ($null -ne $clientJob) {
        if ($clientJob.State -in @('Running', 'NotStarted', 'Blocked')) {
            Stop-Job -Job $clientJob -ErrorAction SilentlyContinue
        }
        Remove-Job -Job $clientJob -Force -ErrorAction SilentlyContinue
    }
    try {
        if (-not $PlanOnly) {
            $finalJarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
            if ($finalJarSha256 -ne $jarSha256) {
                $artifactError = "mcREPL JAR changed during acceptance: started $jarSha256, ended $finalJarSha256."
            }
        }
    } catch {
        $artifactError = "Could not verify the mcREPL JAR after acceptance: $($_.Exception.Message)"
    } finally {
        if ($null -ne $jarLock) { $jarLock.Dispose() }
    }
}

Write-Aggregate $true
$failures = @($results | Where-Object status -ne 'PASS')
Write-Host "FULL RELEASE ACCEPTANCE: pass=$($results.Count - $failures.Count) fail=$($failures.Count) cases=$(@($results | Measure-Object -Property observedCaseCount -Sum).Sum)/$expectedCaseCount report=$report"
if ($null -ne $artifactError) { throw $artifactError }
if ($failures.Count -ne 0) { throw "$($failures.Count) full-release acceptance lane(s) failed." }
