[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java17,
    [Parameter(Mandatory = $true)] [string] $Java21,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup,
    [switch] $Resume
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$serverTest = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$sourceRoot = Join-Path $projectRoot 'src\testMappedSource\java\fixture'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'

function Resolve-JavaExecutable([string] $Value, [string] $Label) {
    if (Test-Path -LiteralPath $Value -PathType Container) {
        $Value = Join-Path $Value 'bin\java.exe'
    }
    if (-not (Test-Path -LiteralPath $Value -PathType Leaf)) {
        throw "$Label executable not found: $Value"
    }
    return (Resolve-Path -LiteralPath $Value).Path
}

function Resolve-MinecraftJava([string] $Version) {
    if ($Version -match '^26\.') { return $resolvedJava25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $resolvedJava21 }
    if ($minor -ge 17) { return $resolvedJava17 }
    return $resolvedJava8
}

function Resolve-MappedSnippet([string] $Version, [string] $SourceNamespace) {
    if ($SourceNamespace -eq 'mojmap') {
        return [pscustomobject]@{
            Source = Join-Path $sourceRoot 'MojmapServerSnippet.java'
            Expected = 'mojmap=current-version-present;mode=server-main'
        }
    }
    if ($SourceNamespace -eq 'feather') {
        return [pscustomobject]@{
            Source = Join-Path $sourceRoot 'FeatherMathServerSnippet.java'
            Expected = 'feather=class-present;mode=server-main'
        }
    }
    if ($SourceNamespace -ne 'mcp') {
        throw "Unsupported Vanilla source namespace: $SourceNamespace"
    }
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
        Source = Join-Path $sourceRoot $file
        Expected = if ($file -in @(
            'McpServerSnippet.java', 'Mcp189ServerSnippet.java',
            'Mcp1122ServerSnippet.java', 'Mcp1132ServerSnippet.java')) {
            'mcp;floor=3;mode=server-main'
        } else { 'mcp=class-present;mode=server-main' }
    }
}

$resolvedJava8 = Resolve-JavaExecutable $Java8 'Java 8'
$resolvedJava17 = Resolve-JavaExecutable $Java17 'Java 17'
$resolvedJava21 = Resolve-JavaExecutable $Java21 'Java 21'
$resolvedJava25 = Resolve-JavaExecutable $Java25 'Java 25'
$resolvedCliJava = Resolve-JavaExecutable $CliJava 'CLI Java'
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}

$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq 'vanilla' -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No generated Vanilla targets match the requested versions.' }
$output = Join-Path $projectRoot 'build\test-results\vanilla-mapped-server-matrix.json'
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$resumePass = @{}
if ($Resume -and (Test-Path -LiteralPath $output -PathType Leaf)) {
    $previous = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
    if ([string]$previous.jarSha256 -eq $jarSha256) {
        foreach ($result in @($previous.results | Where-Object status -eq 'PASS')) {
            $resumePass[[string]$result.profile] = $result
        }
    }
}

$catalogText = & $resolvedCliJava -jar $jar mappings status --loader=vanilla --offline
if ($LASTEXITCODE -ne 0) { throw "mappings status failed with exit code $LASTEXITCODE" }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$profilesByVersion = @{}
foreach ($profile in $catalog.profiles) {
    if ($profile.sourceNamespace -in @('mcp', 'feather')) {
        $profilesByVersion[[string]$profile.minecraftVersion] = $profile
    }
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $targets) {
        $profileName = "vanilla-$($target.minecraftVersion)"
        if ($resumePass.ContainsKey($profileName)) { continue }
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') -Profile $profileName `
                -Java8 $resolvedJava8 -Java17 $resolvedJava17 `
                -Java21 $resolvedJava21 -Java25 $resolvedJava25
        } catch {
            $provisionErrors[$profileName] = $_.Exception.Message
            Write-Error -ErrorAction Continue "$profileName provisioning failed: $($_.Exception.Message)"
        }
    }
}

$results = @()
function Write-MatrixReport([bool] $Complete) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $output) | Out-Null
    $temporary = "$output.tmp"
    [ordered]@{
        schema = 1
        complete = $Complete
        jarSha256 = $jarSha256
        generatedVanillaTargetCount = @(
            $matrix.combinations | Where-Object loader -eq 'vanilla').Count
        selectedTargetCount = $targets.Count
        pinnedOldMappingTargetCount = @($results | Where-Object provider -ne 'mojang').Count
        dynamicMojmapTargetCount = @($results | Where-Object provider -eq 'mojang').Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profileName = "vanilla-$version"
    if ($resumePass.ContainsKey($profileName)) {
        $results += $resumePass[$profileName]
        Write-Host "RESUME PASS: $profileName"
        Write-MatrixReport $false
        continue
    }
    $mappingProfile = $profilesByVersion[$version]
    $sourceNamespace = if ($null -eq $mappingProfile) { 'mojmap' } else {
        [string]$mappingProfile.sourceNamespace
    }
    $mappingVersion = if ($null -eq $mappingProfile) { 'official-dynamic' } else {
        [string]$mappingProfile.mappingVersion
    }
    $snippet = Resolve-MappedSnippet $version $sourceNamespace
    $started = [DateTime]::UtcNow
    Write-Host "=== $profileName / $sourceNamespace / $mappingVersion ==="
    if ($provisionErrors.ContainsKey($profileName)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profileName])"
    } else { try {
        & $serverTest -Profile $profileName -Activation agent-only `
            -Java (Resolve-MinecraftJava $version) -CliJava $resolvedCliJava -ExpectServerMain `
            -MappedSource $snippet.Source -MappedSourceNamespace $sourceNamespace `
            -MappedMinecraftVersion $version -MappedExpectedResult $snippet.Expected `
            -MappedVerifyOffline
        $status = 'PASS'
        $errorText = $null
    } catch {
        Write-Error -ErrorAction Continue "$profileName failed: $($_.Exception.Message)"
        $status = 'FAIL'
        $errorText = $_.Exception.Message
    } }
    $results += [pscustomobject][ordered]@{
        profile = $profileName
        minecraftVersion = $version
        sourceNamespace = $sourceNamespace
        mappingVersion = $mappingVersion
        provider = if ($null -eq $mappingProfile) { 'mojang' } else {
            [string]$mappingProfile.provider
        }
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-MatrixReport $false
}

Write-MatrixReport $true

$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "VANILLA MAPPED MATRIX: selected=$($results.Count) pinned=$(@($results | Where-Object provider -ne 'mojang').Count) dynamic=$(@($results | Where-Object provider -eq 'mojang').Count) pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Vanilla mapped-source target(s) failed." }
