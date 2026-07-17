[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [ValidateSet('vanilla-1.7.10', 'vanilla-1.8.9', 'vanilla-1.12.2', 'vanilla-1.13.2', 'vanilla-1.14.4',
        'vanilla-1.16.5', 'vanilla-1.17.1', 'vanilla-1.20.1', 'vanilla-1.21.4')]
    [string[]] $Profile = @('vanilla-1.7.10', 'vanilla-1.8.9', 'vanilla-1.12.2',
        'vanilla-1.13.2', 'vanilla-1.14.4', 'vanilla-1.16.5', 'vanilla-1.17.1', 'vanilla-1.20.1',
        'vanilla-1.21.4'),
    [ValidateSet('agent-only', 'premain-only')]
    [string[]] $Activation = @('agent-only', 'premain-only'),
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'

if (-not $SkipSetup) {
    & $setup -Profile $Profile `
        -Java8 $Java8 -Java17 $Java17 -Java21 $Java21
}

$cases = @(
    [pscustomobject]@{ Profile = 'vanilla-1.7.10'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.7.10'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.8.9'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.8.9'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.12.2'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.12.2'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.13.2'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.13.2'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.14.4'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.14.4'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.16.5'; Activation = 'agent-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.16.5'; Activation = 'premain-only'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.17.1'; Activation = 'agent-only'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.17.1'; Activation = 'premain-only'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.20.1'; Activation = 'agent-only'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.20.1'; Activation = 'premain-only'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.21.4'; Activation = 'agent-only'; Java = $Java21 },
    [pscustomobject]@{ Profile = 'vanilla-1.21.4'; Activation = 'premain-only'; Java = $Java21 }
) | Where-Object { $_.Profile -in $Profile -and $_.Activation -in $Activation }

$results = @()
foreach ($case in $cases) {
    $name = "$($case.Profile) / $($case.Activation)"
    Write-Host "=== $name ==="
    $started = [DateTime]::UtcNow
    try {
        & $serverTest -Profile $case.Profile -Activation $case.Activation -Java $case.Java `
            -CliJava $Java25 -ExpectServerMain
        $status = 'PASS'
        $errorText = $null
    }
    catch {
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

$outputDirectory = Join-Path $projectRoot 'build/test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 4 | Set-Content `
    -LiteralPath (Join-Path $outputDirectory 'old-vanilla-server-matrix.json') -Encoding UTF8

Write-Host '=== old Vanilla server matrix ==='
$results | Format-Table Profile, Activation, Status, Seconds -AutoSize
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -ne 0) {
    throw "$($failures.Count) old Vanilla server case(s) failed."
}
Write-Host "PASS: $($results.Count) old Vanilla server cases"
