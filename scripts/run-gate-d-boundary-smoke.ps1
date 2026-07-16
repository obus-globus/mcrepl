[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25
)

$ErrorActionPreference = 'Stop'
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$cases = @(
    [pscustomobject]@{ Profile = 'vanilla-26.2'; Activation = 'agent-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'vanilla-26.2'; Activation = 'premain-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'fabric-26.2'; Activation = 'agent-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'forge-26.2'; Activation = 'agent-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'fabric-26.2'; Activation = 'mod-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'forge-26.2'; Activation = 'mod-only'; Java = $Java25; ExpectServerMain = $true },
    [pscustomobject]@{ Profile = 'forge-1.7.10'; Activation = 'mod-only'; Java = $Java8; ExpectServerMain = $true }
)
$results = @()

foreach ($case in $cases) {
    $started = [DateTime]::UtcNow
    Write-Host "Gate D boundary smoke $($case.Profile)/$($case.Activation)"
    & $runner -Profile $case.Profile -Activation $case.Activation -Java $case.Java -CliJava $CliJava `
        -ExpectServerMain:$case.ExpectServerMain
    $results += [pscustomobject]@{
        Profile = $case.Profile
        Activation = $case.Activation
        Status = 'PASS'
        Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
    }
}

$outputDirectory = Join-Path (Split-Path -Parent $PSScriptRoot) 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $outputDirectory 'gate-d-boundary-smoke.json') -Encoding UTF8
$results | Format-Table Profile, Activation, Status, Seconds -AutoSize
Write-Host "PASS: Gate D boundary smoke ($($cases.Count) cases)"
