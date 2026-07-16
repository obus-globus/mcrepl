[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [ValidateSet('forge-1.8.9', 'forge-1.12.2', 'forge-1.13.2', 'forge-1.16.5')]
    [string[]] $Profile = @('forge-1.8.9', 'forge-1.12.2', 'forge-1.13.2', 'forge-1.16.5'),
    [ValidateSet('mod-then-agent', 'agent-only', 'premain-only', 'premain-plus-mod')]
    [string[]] $Activation = @('mod-then-agent', 'agent-only', 'premain-only', 'premain-plus-mod'),
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$setup = Join-Path $PSScriptRoot 'setup-loader-servers.ps1'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$selectedProfiles = @($Profile)
$selectedActivations = @($Activation)

if (-not $SkipSetup) {
    Write-Host '=== provisioning/checking Forge boundary servers ==='
    & $setup -Profile $selectedProfiles -Java8 $Java8
}

$results = @()
foreach ($profileName in $selectedProfiles) {
    foreach ($activationName in $selectedActivations) {
        $name = "$profileName / $activationName"
        Write-Host "=== $name ==="
        $started = [DateTime]::UtcNow
        try {
            & $serverTest -Profile $profileName -Activation $activationName -Java $Java8 -CliJava $Java25
            $status = 'PASS'
            $errorMessage = $null
        }
        catch {
            Write-Error -ErrorAction Continue "$name failed: $($_.Exception.Message)"
            $status = 'FAIL'
            $errorMessage = $_.Exception.Message
        }
        $results += [pscustomobject]@{
            Profile = $profileName
            Activation = $activationName
            Status = $status
            Seconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
            Error = $errorMessage
        }
    }
}

$outputDirectory = Join-Path $projectRoot 'build\test-results'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $outputDirectory 'forge-boundary-matrix.json') -Encoding UTF8

Write-Host '=== Forge boundary matrix ==='
$results | Format-Table Profile, Activation, Status, Seconds -AutoSize
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -ne 0) {
    throw "$($failures.Count) Forge boundary case(s) failed. See build\test-results\forge-boundary-matrix.json."
}
Write-Host "PASS: $($results.Count) Forge boundary cases"
