[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $Profile
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'

$cases = @(
    [pscustomobject]@{ Profile = 'vanilla-1.7.10'; Java = $Java8; Loader = 'vanilla'; Namespace = 'mojang-obf:1.7.10:dedicated-server'; Confidence = 'hook-profile' },
    [pscustomobject]@{ Profile = 'legacy-fabric-1.7.10'; Java = $Java8; Loader = 'legacy-fabric'; Namespace = 'intermediary'; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'forge-1.7.10'; Java = $Java8; Loader = 'forge'; Namespace = 'forge-srg:1.7.10'; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'forge-1.20.1'; Java = $Java17; Loader = 'forge'; Namespace = 'forge-official-srg:1.20.1'; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'fabric-1.21.4'; Java = $Java21; Loader = 'fabric'; Namespace = 'intermediary'; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'vanilla-26.2'; Java = $Java25; Loader = 'vanilla'; Namespace = 'mojmap'; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'fabric-26.2'; Java = $Java25; Loader = 'fabric'; Namespace = $null; Confidence = 'authoritative' },
    [pscustomobject]@{ Profile = 'forge-26.2'; Java = $Java25; Loader = 'forge'; Namespace = 'mojmap'; Confidence = 'authoritative' }
)

$results = [Collections.Generic.List[object]]::new()
foreach ($case in $cases) {
    if ($null -ne $Profile -and $Profile.Count -gt 0 -and $case.Profile -notin $Profile) { continue }
    Write-Host "Identity boundary: $($case.Profile)"
    & $runner -Profile $case.Profile -Java $case.Java -CliJava $CliJava `
        -Activation agent-only -ExpectServerMain
    if ($LASTEXITCODE -ne 0) { throw "$($case.Profile) run exited $LASTEXITCODE" }

    $resultFile = Join-Path $projectRoot ".servers\$($case.Profile)\test-logs\last-agent-only.json"
    $result = Get-Content -LiteralPath $resultFile -Raw | ConvertFrom-Json
    $target = $result.afterAttach.target
    $expectedVersion = $case.Profile.Substring($case.Profile.LastIndexOf('-') + 1)
    if ($case.Profile.EndsWith('1.7.10')) { $expectedVersion = '1.7.10' }
    elseif ($case.Profile.EndsWith('1.20.1')) { $expectedVersion = '1.20.1' }
    elseif ($case.Profile.EndsWith('1.21.4')) { $expectedVersion = '1.21.4' }

    if ($target.minecraftVersion -ne $expectedVersion) {
        throw "$($case.Profile): Minecraft version '$($target.minecraftVersion)', expected '$expectedVersion'"
    }
    if ($target.minecraftVersionConfidence -ne $case.Confidence) {
        throw "$($case.Profile): confidence '$($target.minecraftVersionConfidence)', expected '$($case.Confidence)'"
    }
    if ($target.loader -ne $case.Loader) {
        throw "$($case.Profile): loader '$($target.loader)', expected '$($case.Loader)'"
    }
    if ($null -ne $case.Namespace -and $target.runtimeNamespace -ne $case.Namespace) {
        throw "$($case.Profile): namespace '$($target.runtimeNamespace)', expected '$($case.Namespace)'"
    }
    if ([string]::IsNullOrWhiteSpace([string]$target.runtimeNamespace)) {
        throw "$($case.Profile): runtime namespace is absent"
    }
    if ($target.distributionSide -ne 'dedicated-server' -or -not $target.serverMainAvailable) {
        throw "$($case.Profile): wrong side/lane state: $($target | ConvertTo-Json -Depth 4 -Compress)"
    }
    if (@($target.gameArtifacts).Count -lt 1 -or @($target.compileOrigins).Count -lt 1) {
        throw "$($case.Profile): typed artifact origins are absent"
    }
    foreach ($origin in @($target.gameArtifacts) + @($target.compileOrigins)) {
        if ([string]::IsNullOrWhiteSpace([string]$origin.kind) -or
            [string]::IsNullOrWhiteSpace([string]$origin.identifier)) {
            throw "$($case.Profile): malformed typed origin: $($origin | ConvertTo-Json -Compress)"
        }
    }
    $results.Add([pscustomobject]@{
        profile = $case.Profile
        version = $target.minecraftVersion
        confidence = $target.minecraftVersionConfidence
        loader = $target.loader
        loaderVersion = $target.loaderVersion
        namespace = $target.runtimeNamespace
        gameArtifacts = @($target.gameArtifacts).Count
        compileOrigins = @($target.compileOrigins).Count
    })
}

$report = Join-Path $projectRoot 'build\reports\target-identity-matrix.json'
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
$results | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $report -Encoding UTF8
$results | Format-Table -AutoSize
Write-Host "PASS: target identity boundary matrix ($($results.Count) profiles)"
Write-Host "Report: $report"
