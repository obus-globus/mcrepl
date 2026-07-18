[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [ValidateSet('fabric', 'legacy-fabric', 'forge', 'neoforge')]
    [string[]] $Loader = @('fabric', 'legacy-fabric', 'forge', 'neoforge'),
    [string[]] $MinecraftVersion,
    [ValidateSet('mod-only', 'agent-only', 'premain-only', 'mod-then-agent', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'mod-only', 'agent-only', 'premain-only', 'mod-then-agent', 'premain-plus-mod'),
    [switch] $SkipSetup,
    [switch] $SkipTargetRefresh,
    [switch] $PlanOnly,
    [switch] $RetryFailures,
    [switch] $StopOnFailure
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
$outputFile = Join-Path $projectRoot 'build\test-results\loader-release-matrix.json'
if (-not $SkipTargetRefresh -or -not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$targetMatrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json

function Resolve-MinecraftJava([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    if ($parts.Length -lt 2 -or $parts[0] -ne '1') {
        throw "Cannot select a Java runtime for Minecraft $Version"
    }
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

$targets = @($targetMatrix.combinations | Where-Object {
    $Loader -contains $_.loader -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No generated loader targets match the requested filters.' }

$cases = foreach ($target in $targets) {
    foreach ($mode in $Activation) {
        [pscustomobject][ordered]@{
            profile = "$($target.loader)-$($target.minecraftVersion)"
            loader = [string]$target.loader
            minecraftVersion = [string]$target.minecraftVersion
            loaderVersion = [string]$target.loaderVersion
            activation = $mode
            java = Resolve-MinecraftJava ([string]$target.minecraftVersion)
        }
    }
}

if ($PlanOnly) {
    $planFile = Join-Path $projectRoot 'build\reports\loader-release-plan.json'
    [ordered]@{
        schema = 1
        generatedCombinationCount = [int]$targetMatrix.combinationCount
        selectedLoaderTargetCount = $targets.Count
        caseCount = @($cases).Count
        activations = @($Activation)
        cases = @($cases | Select-Object profile, loader, minecraftVersion, loaderVersion, activation)
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $planFile -Encoding UTF8
    Write-Host "LOADER PLAN: targets=$($targets.Count) cases=$(@($cases).Count) report=$planFile"
    return
}

$prior = @()
if ($RetryFailures) {
    if (-not (Test-Path -LiteralPath $outputFile -PathType Leaf)) {
        throw "No prior loader matrix exists to retry: $outputFile"
    }
    $priorDocument = Get-Content -LiteralPath $outputFile -Raw | ConvertFrom-Json
    $prior = @($priorDocument.results)
    $failedKeys = @($prior | Where-Object status -eq 'FAIL' |
        ForEach-Object { "$($_.profile)|$($_.activation)" })
    $cases = @($cases | Where-Object { $failedKeys -contains "$($_.profile)|$($_.activation)" })
    if ($cases.Count -eq 0) {
        Write-Host 'PASS: prior loader release matrix has no requested failures to retry'
        return
    }
}

$results = @()
$provisionErrors = @{}

function Merge-PriorResults([object[]] $Current) {
    if (-not $RetryFailures) { return @($Current) }
    $keys = @($Current | ForEach-Object { "$($_.profile)|$($_.activation)" })
    return @($prior | Where-Object {
        $keys -notcontains "$($_.profile)|$($_.activation)"
    }) + @($Current)
}

function Write-MatrixReport([object[]] $Current, [bool] $Complete) {
    $documentResults = @(Merge-PriorResults $Current)
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $outputFile) | Out-Null
    $temporary = "$outputFile.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        generatedCombinationCount = [int]$targetMatrix.combinationCount
        selectedLoaderTargetCount = $targets.Count
        plannedCaseCount = @($cases).Count
        activations = @($Activation)
        results = $documentResults
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $outputFile -Force
}

if (-not $SkipSetup) {
    foreach ($profile in @($cases.profile | Select-Object -Unique)) {
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profile `
                -Java8 $Java8 -Java17 $Java17 `
                -Java21 $Java21 -Java25 $Java25
        } catch {
            $provisionErrors[$profile] = $_.Exception.Message
            Write-Error -ErrorAction Continue "$profile provisioning failed: $($_.Exception.Message)"
        }
    }
}

foreach ($case in $cases) {
    $started = [DateTime]::UtcNow
    Write-Host "=== $($case.profile) / $($case.activation) ==="
    if ($provisionErrors.ContainsKey($case.profile)) {
        $status = 'FAIL'
        $message = "provisioning failed: $($provisionErrors[$case.profile])"
    } else { try {
        & (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') -Profile $case.profile `
            -Activation $case.activation -ExpectServerMain -Java $case.java -CliJava $CliJava
        $status = 'PASS'
        $message = $null
    }
    catch {
        $status = 'FAIL'
        $message = $_.Exception.Message
        Write-Error -ErrorAction Continue "$($case.profile) / $($case.activation) failed: $message"
    } }
    $results += [pscustomobject][ordered]@{
        profile = $case.profile
        loader = $case.loader
        minecraftVersion = $case.minecraftVersion
        loaderVersion = $case.loaderVersion
        activation = $case.activation
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $message
    }
    Write-MatrixReport $results $false
    if ($status -eq 'FAIL' -and $StopOnFailure) { break }
}

$completedAllCases = @($results).Count -eq @($cases).Count
$results = @(Merge-PriorResults $results)
Write-MatrixReport $results $completedAllCases

$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "LOADER MATRIX: pass=$(@($results | Where-Object status -eq 'PASS').Count) fail=$($failures.Count) report=$outputFile"
if ($failures.Count -ne 0) { throw "$($failures.Count) loader release matrix case(s) failed." }
