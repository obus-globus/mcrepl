[CmdletBinding()]
param(
    [ValidateSet('fabric', 'legacy-fabric')]
    [string] $Loader = 'fabric',
    [string[]] $MinecraftVersion,
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod'),
    [switch] $SkipSetup,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
$report = Join-Path $projectRoot "build\test-results\${Loader}-client-release-matrix.json"
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq $Loader -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw "No generated $Loader client targets match the requested versions." }

if ($PlanOnly) {
    $plan = Join-Path $projectRoot "build\reports\${Loader}-client-release-plan.json"
    $cases = foreach ($target in $targets) {
        foreach ($mode in $Activation) {
            [ordered]@{
                profile = "${Loader}-client-$($target.minecraftVersion)"
                minecraftVersion = [string]$target.minecraftVersion
                loaderVersion = [string]$target.loaderVersion
                activation = $mode
            }
        }
    }
    [ordered]@{
        schema = 1
        loader = $Loader
        generatedTargetCount = @(
            $matrix.combinations | Where-Object loader -eq $Loader).Count
        selectedTargetCount = $targets.Count
        activations = @($Activation)
        caseCount = @($cases).Count
        cases = @($cases)
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $plan -Encoding UTF8
    Write-Host "$($Loader.ToUpperInvariant()) CLIENT PLAN: targets=$($targets.Count) cases=$(@($cases).Count) report=$plan"
    return
}

function Select-Java([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Count -gt 2) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    return $Java8
}

$results = @()
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        loader = $Loader
        generatedTargetCount = @(
            $matrix.combinations | Where-Object loader -eq $Loader).Count
        selectedTargetCount = $targets.Count
        activations = @($Activation)
        plannedCaseCount = $targets.Count * $Activation.Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $provisionError = $null
    if (-not $SkipSetup) {
        try {
            & (Join-Path $PSScriptRoot 'setup-fabric-client.ps1') -Loader $Loader -Version $version `
                -LoaderVersion ([string]$target.loaderVersion) -IncludeAssets
        } catch {
            $provisionError = $_.Exception.Message
            Write-Error -ErrorAction Continue "${Loader}-client-$version provisioning failed: $provisionError"
        }
    }
    foreach ($mode in $Activation) {
        $started = [DateTime]::UtcNow
        $errorText = $provisionError
        if ($null -eq $errorText) {
            try {
                & (Join-Path $PSScriptRoot 'run-vanilla-client-hook-test.ps1') `
                    -Loader $Loader -Version $version -Java (Select-Java $version) `
                    -CliJava $CliJava -Activation $mode
            } catch {
                $errorText = $_.Exception.Message
                Write-Error -ErrorAction Continue "${Loader}-client-$version / $mode failed: $errorText"
            }
        }
        $results += [pscustomobject][ordered]@{
            profile = "${Loader}-client-$version"
            minecraftVersion = $version
            loaderVersion = [string]$target.loaderVersion
            activation = $mode
            status = if ($null -eq $errorText) { 'PASS' } else { 'FAIL' }
            durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
            error = $errorText
        }
        Write-MatrixReport $false
    }
}

Write-MatrixReport $true
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "$($Loader.ToUpperInvariant()) CLIENT MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$report"
if ($failures.Count -ne 0) {
    throw "$($failures.Count) $Loader client release/activation case(s) failed."
}
