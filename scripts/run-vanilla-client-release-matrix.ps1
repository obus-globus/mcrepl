[CmdletBinding()]
param(
    [string[]] $MinecraftVersion,
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('agent-only', 'premain-only')]
    [string[]] $Activation = @('agent-only', 'premain-only'),
    [switch] $SkipSetup,
    [switch] $Resume
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'JavaHome.ps1')
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$report = Join-Path $projectRoot 'build\test-results\vanilla-client-release-matrix.json'
if ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) {
    $manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    $MinecraftVersion = @()
    foreach ($entry in $manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $MinecraftVersion += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($MinecraftVersion.Count -eq 0 -or $MinecraftVersion[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
    }
}

function Select-Java([string] $Version) {
    if ($Version -match '^26\.') { return (Assert-JavaHome $Java25 'Java25' 'JAVA25_HOME') }
    $parts = $Version.Split('.')
    $minor = if ($parts.Count -gt 1) { [int]$parts[1] } else { 0 }
    $patch = if ($parts.Count -gt 2) { [int]$parts[2] } else { 0 }
    if ($minor -gt 21 -or ($minor -eq 21) -or ($minor -eq 20 -and $patch -ge 5)) { return (Assert-JavaHome $Java21 'Java21' 'JAVA21_HOME') }
    if ($minor -ge 17) { return (Assert-JavaHome $Java17 'Java17' 'JAVA17_HOME') }
    return (Assert-JavaHome $Java8 'Java8' 'JAVA8_HOME')
}

if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$resolvedCliJava = if (Test-Path -LiteralPath (Assert-JavaHome $CliJava 'CliJava' 'JAVA25_HOME') -PathType Container) {
    Join-Path $CliJava 'bin\java.exe'
} else { $CliJava }
if (-not (Test-Path -LiteralPath $resolvedCliJava -PathType Leaf)) {
    throw "CLI Java executable not found: $resolvedCliJava"
}
$catalogText = & $resolvedCliJava -jar $jar mappings status --loader=vanilla --offline
if ($LASTEXITCODE -ne 0) { throw 'Could not read the offline Vanilla mapping catalog.' }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$mappingProfiles = @{}
foreach ($mappingProfile in @($catalog.profiles)) {
    $mappingProfiles[[string]$mappingProfile.minecraftVersion] = $mappingProfile
}
function Resolve-MappedSnippet([string] $Version) {
    $mappingProfile = $mappingProfiles[$Version]
    $namespace = if ($null -eq $mappingProfile) { 'mojmap' }
        elseif ($null -ne $mappingProfile.sourceNamespaces) {
            [string]@($mappingProfile.sourceNamespaces)[0]
        } else { [string]$mappingProfile.sourceNamespace }
    if ($namespace -eq 'mojmap') {
        return [pscustomobject]@{
            Namespace = 'mojmap'
            Source = Join-Path $projectRoot 'src\testMappedSource\java\fixture\MojmapClientClassSnippet.java'
            Expected = 'mojmap-client=class-present;mode=client-main'
        }
    }
    if ($namespace -eq 'feather') {
        return [pscustomobject]@{
            Namespace = 'feather'
            Source = Join-Path $projectRoot 'src\testMappedSource\java\fixture\FeatherMathServerSnippet.java'
            Expected = 'feather=class-present;mode=client-main'
        }
    }
    if ($namespace -ne 'mcp') { throw "Unsupported Vanilla client source namespace: $namespace" }
    $file = switch ($Version) {
        '1.7.10' { 'McpServerSnippet.java' }
        '1.8.9' { 'Mcp189ServerSnippet.java' }
        '1.12.2' { 'Mcp1122ServerSnippet.java' }
        '1.13.2' { 'Mcp1132ServerSnippet.java' }
        default {
            if ($Version -in @('1.8', '1.8.8')) { 'McpUtilServerSnippet.java' }
            else { 'McpUtilMathServerSnippet.java' }
        }
    }
    return [pscustomobject]@{
        Namespace = 'mcp'
        Source = Join-Path $projectRoot "src\testMappedSource\java\fixture\$file"
        Expected = if ($file -in @(
            'McpServerSnippet.java', 'Mcp189ServerSnippet.java',
            'Mcp1122ServerSnippet.java', 'Mcp1132ServerSnippet.java')) {
            'mcp;floor=3;mode=client-main'
        } else { 'mcp=class-present;mode=client-main' }
    }
}
$resumePass = @{}
if ($Resume -and (Test-Path -LiteralPath $report -PathType Leaf)) {
    $previous = Get-Content -LiteralPath $report -Raw | ConvertFrom-Json
    if ([string]$previous.jarSha256 -eq $jarSha256) {
        foreach ($result in @($previous.results | Where-Object status -eq 'PASS')) {
            $resumePass["$($result.minecraftVersion)|$($result.activation)"] = $result
        }
    }
}
$results = @()
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $report) | Out-Null
    $temporary = "$report.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        jarSha256 = $jarSha256
        selectedVersionCount = $MinecraftVersion.Count
        activations = @($Activation)
        results = $results
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

foreach ($version in $MinecraftVersion) {
    $mapped = Resolve-MappedSnippet $version
    $provisionError = $null
    $missingModes = @($Activation | Where-Object {
        -not $resumePass.ContainsKey("$version|$_")
    })
    if (-not $SkipSetup -and $missingModes.Count -ne 0) {
        try {
            & (Join-Path $PSScriptRoot 'setup-vanilla-client.ps1') -Version $version -IncludeAssets
        } catch {
            $provisionError = $_.Exception.Message
            Write-Error -ErrorAction Continue "vanilla-client-$version provisioning failed: $provisionError"
        }
    }
    foreach ($mode in $Activation) {
        $key = "$version|$mode"
        if ($resumePass.ContainsKey($key)) {
            $results += $resumePass[$key]
            Write-Host "RESUME PASS: vanilla-client-$version / $mode"
            Write-MatrixReport $false
            continue
        }
        $started = [DateTime]::UtcNow
        $errorText = $provisionError
        if ($null -eq $errorText) {
            try {
                & (Join-Path $PSScriptRoot 'run-vanilla-client-hook-test.ps1') `
                    -Version $version -Java (Select-Java $version) -CliJava $CliJava `
                    -Activation $mode -MappedSource $mapped.Source `
                    -MappedSourceNamespace $mapped.Namespace `
                    -MappedExpectedResult $mapped.Expected -MappedVerifyOffline
            } catch {
                $errorText = $_.Exception.Message
                Write-Error -ErrorAction Continue `
                    "vanilla-client-$version / $mode failed: $errorText"
            }
        }
        $results += [ordered]@{
            minecraftVersion = $version
            sourceNamespace = $mapped.Namespace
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
Write-Host "VANILLA CLIENT MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$report"
if ($failures.Count -ne 0) {
    throw "$($failures.Count) Vanilla client release/activation case(s) failed."
}
