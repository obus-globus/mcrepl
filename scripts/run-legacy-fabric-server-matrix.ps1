[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [ValidateSet('legacy-fabric-1.7.10', 'legacy-fabric-1.12.2')]
    [string[]] $Profile = @('legacy-fabric-1.7.10', 'legacy-fabric-1.12.2'),
    [ValidateSet('mod-then-agent', 'mod-only', 'agent-only', 'premain-only', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'mod-then-agent', 'mod-only', 'agent-only', 'premain-only', 'premain-plus-mod'
    ),
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'

if (-not $SkipSetup) {
    & $setup -Profile $Profile -Java8 $Java8
}

$cases = foreach ($profileName in $Profile) {
    foreach ($activationName in $Activation) {
        [pscustomobject]@{ Profile = $profileName; Activation = $activationName }
    }
}

$results = @()
foreach ($case in $cases) {
    $name = "$($case.Profile) / $($case.Activation)"
    Write-Host "=== $name ==="
    $started = [DateTime]::UtcNow
    try {
        & $serverTest -Profile $case.Profile -Activation $case.Activation -Java $Java8 `
            -CliJava $Java25 -ExpectServerMain
        $status = 'PASS'
        $errorText = $null
    } catch {
        Write-Error -ErrorAction Continue "$name failed: $($_.Exception.Message)"
        $status = 'FAIL'
        $errorText = $_.Exception.Message
    }
    $results += [pscustomobject]@{
        Profile = $case.Profile
        Activation = $case.Activation
        Status = $status
        Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        Error = $errorText
    }
}

$outputDirectory = Join-Path $projectRoot 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 4 | Set-Content `
    -LiteralPath (Join-Path $outputDirectory 'legacy-fabric-server-matrix.json') -Encoding UTF8

Write-Host '=== Legacy Fabric server matrix ==='
$results | Format-Table Profile, Activation, Status, Seconds -AutoSize
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -ne 0) { throw "$($failures.Count) Legacy Fabric server case(s) failed." }
Write-Host "PASS: $($results.Count) Legacy Fabric server cases"
