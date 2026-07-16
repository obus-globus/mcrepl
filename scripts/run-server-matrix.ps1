[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [switch] $SkipSetup,
    [switch] $SkipLocalAgent,
    [switch] $RetryFailures
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$localAgent = Join-Path $PSScriptRoot 'run-local-agent-test.ps1'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'

if (-not $SkipLocalAgent) {
    Write-Host '=== local CLI, premain, and dynamic-attach regression ==='
    & $localAgent
}

if (-not $SkipSetup) {
    Write-Host '=== provisioning/checking isolated server distributions ==='
    & $setup -Java8 $Java8 -Java17 $Java17 -Java21 $Java21 -Java25 $Java25
}

$cases = @(
    [pscustomobject]@{ Profile = 'vanilla-1.7.10'; Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.7.10'; Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.8.9'; Activation = 'agent-only';      Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.8.9'; Activation = 'premain-only';    Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.12.2'; Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.12.2'; Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.13.2'; Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.13.2'; Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.16.5'; Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.16.5'; Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.17.1'; Activation = 'agent-only';     Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.17.1'; Activation = 'premain-only';   Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.20.1'; Activation = 'agent-only';     Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.20.1'; Activation = 'premain-only';   Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.21.4'; Activation = 'agent-only';     Java = $Java21 },
    [pscustomobject]@{ Profile = 'vanilla-1.21.4'; Activation = 'premain-only';   Java = $Java21 },
    [pscustomobject]@{ Profile = 'vanilla-26.2';   Activation = 'agent-only';     Java = $Java25 },
    [pscustomobject]@{ Profile = 'vanilla-26.2';   Activation = 'premain-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.12.2'; Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.12.2'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.12.2'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.12.2'; Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'fabric-26.2';   Activation = 'mod-then-agent'; Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-26.2';   Activation = 'agent-only';     Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-26.2';   Activation = 'premain-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-26.2';   Activation = 'premain-plus-mod'; Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';    Activation = 'mod-then-agent'; Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';    Activation = 'agent-only';     Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';    Activation = 'premain-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';    Activation = 'premain-plus-mod'; Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Activation = 'mod-then-agent'; Java = $Java21 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Activation = 'agent-only';     Java = $Java21 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Activation = 'premain-only';   Java = $Java21 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Activation = 'premain-plus-mod'; Java = $Java21 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';  Activation = 'mod-then-agent'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';  Activation = 'agent-only';     Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';  Activation = 'premain-only';   Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';  Activation = 'premain-plus-mod'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';  Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';  Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';  Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';  Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';  Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';  Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';  Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';  Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';  Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';  Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';  Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';  Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';   Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';   Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';   Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';   Activation = 'premain-plus-mod'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';  Activation = 'mod-then-agent'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';  Activation = 'agent-only';     Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';  Activation = 'premain-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';  Activation = 'premain-plus-mod'; Java = $Java8 }
)

$outputDirectory = Join-Path $projectRoot 'build\test-results'
$outputFile = Join-Path $outputDirectory 'server-matrix.json'
$priorResults = @()
if ($RetryFailures) {
    if (-not (Test-Path -LiteralPath $outputFile -PathType Leaf)) {
        throw "No prior server matrix exists to retry: $outputFile"
    }
    $priorResults = @(Get-Content -LiteralPath $outputFile -Raw | ConvertFrom-Json)
    $failedKeys = @($priorResults | Where-Object Status -eq 'FAIL' |
        ForEach-Object { "$($_.Profile)|$($_.Activation)" })
    $cases = @($cases | Where-Object { $failedKeys -contains "$($_.Profile)|$($_.Activation)" })
    if ($cases.Count -eq 0) {
        Write-Host 'PASS: prior server matrix has no failures to retry'
        return
    }
}

$results = @()
foreach ($case in $cases) {
    $name = "$($case.Profile) / $($case.Activation)"
    Write-Host "=== $name ==="
    $started = [DateTime]::UtcNow
    try {
        & $serverTest -Profile $case.Profile -Activation $case.Activation -Java $case.Java -CliJava $Java25 `
            -ExpectServerMain
        $results += [pscustomobject]@{
            Profile = $case.Profile
            Activation = $case.Activation
            Status = 'PASS'
            Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
            Error = $null
        }
    }
    catch {
        $expectedLog = $case.PSObject.Properties['ExpectedLog']
        $logText = ''
        if ($null -ne $expectedLog) {
            $logDirectory = Join-Path (Join-Path (Join-Path $projectRoot '.servers') $case.Profile) 'test-logs'
            $logText = ((Get-Content -LiteralPath (Join-Path $logDirectory 'server.out.log') -Raw -ErrorAction SilentlyContinue) +
                (Get-Content -LiteralPath (Join-Path $logDirectory 'server.err.log') -Raw -ErrorAction SilentlyContinue))
        }
        if ($null -ne $expectedLog -and $logText -match [regex]::Escape([string]$expectedLog.Value)) {
            Write-Host "EXPECTED REJECTION: $name ($($expectedLog.Value))"
            $status = 'EXPECTED_REJECTION'
        } else {
            Write-Error -ErrorAction Continue "$name failed: $($_.Exception.Message)"
            $status = 'FAIL'
        }
        $results += [pscustomobject]@{
            Profile = $case.Profile
            Activation = $case.Activation
            Status = $status
            Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
            Error = $_.Exception.Message
        }
    }
}

New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
if ($RetryFailures) {
    $retryKeys = @($cases | ForEach-Object { "$($_.Profile)|$($_.Activation)" })
    $results = @($priorResults | Where-Object { $retryKeys -notcontains "$($_.Profile)|$($_.Activation)" }) + $results
}
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $outputFile -Encoding UTF8

Write-Host '=== server matrix ==='
$results | Format-Table Profile, Activation, Status, Seconds -AutoSize
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -ne 0) {
    throw "$($failures.Count) server matrix case(s) failed. See build\test-results\server-matrix.json."
}
$expectedRejections = @($results | Where-Object Status -eq 'EXPECTED_REJECTION')
Write-Host "PASS: $(@($results | Where-Object Status -eq 'PASS').Count) supported cases; $($expectedRejections.Count) expected rejection(s)"
