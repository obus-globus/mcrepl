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
$sourceRoot = Join-Path $projectRoot 'src\testMappedSource\java\spike'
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

function Resolve-MappedSnippet([object] $MappingProfile) {
    if ($MappingProfile.sourceNamespace -eq 'mojmap') {
        return [pscustomobject]@{
            Source = Join-Path $sourceRoot 'MojmapServerSnippet.java'
            Expected = 'mojmap=current-version-present;mode=server-main'
        }
    }
    if ($MappingProfile.sourceNamespace -ne 'mcp') {
        throw "Unsupported Forge source namespace: $($MappingProfile.sourceNamespace)"
    }
    $version = [string]$MappingProfile.minecraftVersion
    $file = switch ($version) {
        '1.7.10' { 'McpServerSnippet.java' }
        '1.8.9' { 'Mcp189ServerSnippet.java' }
        '1.12.2' { 'Mcp1122ServerSnippet.java' }
        '1.13.2' { 'Mcp1132ServerSnippet.java' }
        default {
            if ($version -in @('1.8', '1.8.8')) { 'McpUtilServerSnippet.java' }
            else { 'McpUtilMathServerSnippet.java' }
        }
    }
    return [pscustomobject]@{
        Source = Join-Path $sourceRoot $file
        Expected = if ($file -in @(
            'McpServerSnippet.java', 'Mcp189ServerSnippet.java',
            'Mcp1122ServerSnippet.java', 'Mcp1132ServerSnippet.java')) {
            'mcp;floor=3;mode=server-main'
        } else {
            'mcp=class-present;mode=server-main'
        }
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
$allTargets = @($matrix.combinations | Where-Object loader -eq 'forge')
$requestedTargets = @($allTargets | Where-Object {
    ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion
})
if ($requestedTargets.Count -eq 0) { throw 'No generated Forge targets match the requested versions.' }

$catalogText = & $resolvedCliJava -jar $jar mappings status --loader=forge --offline
if ($LASTEXITCODE -ne 0) { throw "mappings status failed with exit code $LASTEXITCODE" }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$profilesByTarget = @{}
foreach ($mappingProfile in $catalog.profiles) {
    $profilesByTarget["$($mappingProfile.minecraftVersion)|$($mappingProfile.loaderVersion)"] = $mappingProfile
}

$selected = @($requestedTargets | Where-Object {
    $profilesByTarget.ContainsKey("$($_.minecraftVersion)|$($_.loaderVersion)")
})
$missing = @($requestedTargets | Where-Object {
    -not $profilesByTarget.ContainsKey("$($_.minecraftVersion)|$($_.loaderVersion)")
})
if ($selected.Count -eq 0) {
    throw 'None of the requested generated Forge targets has an exact mapping profile.'
}
$output = Join-Path $projectRoot 'build\test-results\forge-mapped-server-matrix.json'
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$resumePass = @{}
if ($Resume -and (Test-Path -LiteralPath $output -PathType Leaf)) {
    $previous = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
    if ([string]$previous.jarSha256 -eq $jarSha256) {
        foreach ($result in @($previous.results | Where-Object status -eq 'PASS')) {
            $resumePass["$($result.profile)|$($result.loaderVersion)"] = $result
        }
    }
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $selected) {
        $profileName = "forge-$($target.minecraftVersion)"
        if ($resumePass.ContainsKey("$profileName|$($target.loaderVersion)")) { continue }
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
        generatedForgeTargetCount = $allTargets.Count
        requestedTargetCount = $requestedTargets.Count
        exactMappedTargetCount = $selected.Count
        missingExactMappingTargets = @($missing | ForEach-Object {
            [ordered]@{
                minecraftVersion = [string]$_.minecraftVersion
                loaderVersion = [string]$_.loaderVersion
            }
        })
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $output -Force
}

foreach ($target in $selected) {
    $version = [string]$target.minecraftVersion
    $mappingProfile = $profilesByTarget["$version|$($target.loaderVersion)"]
    $snippet = Resolve-MappedSnippet $mappingProfile
    $profileName = "forge-$version"
    $resumeKey = "$profileName|$($target.loaderVersion)"
    if ($resumePass.ContainsKey($resumeKey)) {
        $results += $resumePass[$resumeKey]
        Write-Host "RESUME PASS: $profileName"
        Write-MatrixReport $false
        continue
    }
    $started = [DateTime]::UtcNow
    Write-Host "=== $profileName / Forge $($target.loaderVersion) / $($mappingProfile.sourceNamespace) ==="
    if ($provisionErrors.ContainsKey($profileName)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profileName])"
    } else { try {
        & $serverTest -Profile $profileName -Activation agent-only `
            -Java (Resolve-MinecraftJava $version) -CliJava $resolvedCliJava -ExpectServerMain `
            -MappedSource $snippet.Source -MappedSourceNamespace $mappingProfile.sourceNamespace `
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
        loaderVersion = [string]$target.loaderVersion
        sourceNamespace = [string]$mappingProfile.sourceNamespace
        mappingFormat = [string]$mappingProfile.mappingFormat
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
    Write-MatrixReport $false
}

Write-MatrixReport $true

$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "FORGE MAPPED MATRIX: generated=$($allTargets.Count) exact=$($selected.Count) missing=$($missing.Count) pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($missing.Count -ne 0) {
    Write-Warning ("No exact current-loader mapping profile: " +
        (($missing | ForEach-Object { "$($_.minecraftVersion)/$($_.loaderVersion)" }) -join ', '))
}
if ($failures.Count -ne 0) { throw "$($failures.Count) Forge mapped-source target(s) failed." }
