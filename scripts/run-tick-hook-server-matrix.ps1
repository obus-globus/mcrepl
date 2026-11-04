[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [ValidateSet('vanilla-26.2', 'fabric-26.2', 'forge-26.2', 'fabric-1.21.4', 'forge-1.20.1',
        'forge-1.16.5', 'forge-1.13.2', 'forge-1.12.2', 'forge-1.8.9', 'forge-1.7.10')]
    [string[]] $Profile
)

$ErrorActionPreference = 'Stop'
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$cases = @(
    [pscustomobject]@{ Profile = 'vanilla-26.2';   Activation = 'agent-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'vanilla-26.2';   Activation = 'premain-only'; Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-26.2';    Activation = 'agent-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';     Activation = 'agent-only';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4';  Activation = 'agent-only';   Java = $Java21 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';   Activation = 'agent-only';   Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';   Activation = 'agent-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';   Activation = 'agent-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';   Activation = 'agent-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';    Activation = 'agent-only';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';   Activation = 'agent-only';   Java = $Java8 }
)
$results = @()
if ($Profile.Count -ne 0) {
    $cases = @($cases | Where-Object { $Profile -contains $_.Profile })
}

foreach ($case in $cases) {
    Write-Host "tick hook $($case.Profile) activation=$($case.Activation)"
    & $runner -Profile $case.Profile -Activation $case.Activation -Java $case.Java -CliJava $CliJava `
        -ExpectServerMain
    if ($LASTEXITCODE -ne 0) {
        throw "tick-hook case failed: $($case.Profile)/$($case.Activation)"
    }
    $snapshot = Join-Path (Split-Path -Parent $PSScriptRoot) `
        ".servers\$($case.Profile)\test-logs\last-$($case.Activation).json"
    $results += Get-Content -LiteralPath $snapshot -Raw | ConvertFrom-Json
}

$outputDirectory = Join-Path (Split-Path -Parent $PSScriptRoot) 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $outputDirectory 'tick-hook-server-matrix.json') -Encoding UTF8
Write-Host "PASS: tick-hook cross-version server matrix ($($cases.Count) cases)"
