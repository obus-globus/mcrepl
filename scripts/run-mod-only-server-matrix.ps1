[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25
)

$ErrorActionPreference = 'Stop'
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$cases = @(
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.12.2'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'fabric-26.2';   Java = $Java25 },
    [pscustomobject]@{ Profile = 'forge-26.2';    Java = $Java25 },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Java = $Java21 },
    [pscustomobject]@{ Profile = 'forge-1.20.1';  Java = $Java17 },
    [pscustomobject]@{ Profile = 'forge-1.16.5';  Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.13.2';  Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.12.2';  Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.8.9';   Java = $Java8 },
    [pscustomobject]@{ Profile = 'forge-1.7.10';  Java = $Java8 }
)
$results = @()

foreach ($case in $cases) {
    $started = [DateTime]::UtcNow
    Write-Host "Mod-only scheduling $($case.Profile)"
    & $runner -Profile $case.Profile -Activation mod-only -Java $case.Java -CliJava $CliJava -ExpectServerMain
    $results += [pscustomobject]@{
        Profile = $case.Profile
        Status = 'PASS'
        Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
    }
}

$outputDirectory = Join-Path (Split-Path -Parent $PSScriptRoot) 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath `
    (Join-Path $outputDirectory 'mod-only-server-matrix.json') -Encoding UTF8
$results | Format-Table Profile, Status, Seconds -AutoSize
Write-Host "PASS: mod-only server scheduling matrix ($($cases.Count) cases)"
