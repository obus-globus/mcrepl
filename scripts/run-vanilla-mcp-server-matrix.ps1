[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [Parameter(Mandatory = $true)] [string] $Java25,
    [string] $CliJava = $Java25,
    [string[]] $MinecraftVersion,
    [switch] $SkipSetup
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$sourceRoot = Join-Path $projectRoot 'src\testMappedSource\java\fixture'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$cli = if (Test-Path -LiteralPath $CliJava -PathType Container) {
    Join-Path $CliJava 'bin\java.exe'
} else { $CliJava }
$catalogText = & $cli -jar $jar mappings status --loader=vanilla --offline
if ($LASTEXITCODE -ne 0) { throw "mappings status failed with exit code $LASTEXITCODE" }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$mcpProfiles = @($catalog.profiles | Where-Object sourceNamespace -eq 'mcp')
$profilesByVersion = @{}
foreach ($profile in $mcpProfiles) { $profilesByVersion[[string]$profile.minecraftVersion] = $profile }
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq 'vanilla' -and $profilesByVersion.ContainsKey([string]$_.minecraftVersion) -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw 'No exact Vanilla MCP targets match the requested versions.' }

function Resolve-Snippet([string] $Version) {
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
    [pscustomobject]@{
        Source = Join-Path $sourceRoot $file
        Expected = if ($file -in @(
            'McpServerSnippet.java', 'Mcp189ServerSnippet.java',
            'Mcp1122ServerSnippet.java', 'Mcp1132ServerSnippet.java')) {
            'mcp;floor=3;mode=server-main'
        } else { 'mcp=class-present;mode=server-main' }
    }
}

$provisionErrors = @{}
if (-not $SkipSetup) {
    foreach ($target in $targets) {
        $profileName = "vanilla-$($target.minecraftVersion)"
        try {
            & (Join-Path $PSScriptRoot 'setup-loader-servers.ps1') `
                -Profile $profileName -Java8 $Java8
        } catch {
            $provisionErrors[$profileName] = $_.Exception.Message
            Write-Error -ErrorAction Continue "$profileName provisioning failed: $($_.Exception.Message)"
        }
    }
}

$results = @()
foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profileName = "vanilla-$version"
    $snippet = Resolve-Snippet $version
    $started = [DateTime]::UtcNow
    Write-Host "=== $profileName / MCP $($profilesByVersion[$version].mappingVersion) ==="
    if ($provisionErrors.ContainsKey($profileName)) {
        $status = 'FAIL'
        $errorText = "provisioning failed: $($provisionErrors[$profileName])"
    } else { try {
        & (Join-Path $PSScriptRoot 'run-loader-server-test.ps1') `
            -Profile $profileName -Activation agent-only -Java $Java8 -CliJava $cli `
            -ExpectServerMain -MappedSource $snippet.Source -MappedSourceNamespace mcp `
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
        mappingVersion = [string]$profilesByVersion[$version].mappingVersion
        mappingFormat = [string]$profilesByVersion[$version].mappingFormat
        status = $status
        durationSeconds = [Math]::Round(([DateTime]::UtcNow - $started).TotalSeconds, 1)
        error = $errorText
    }
}

$output = Join-Path $projectRoot 'build\test-results\vanilla-mcp-server-matrix.json'
[ordered]@{
    schema = 1
    exactVanillaMcpProfileCount = $mcpProfiles.Count
    selectedTargetCount = $targets.Count
    results = $results
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $output -Encoding UTF8
$failures = @($results | Where-Object status -eq 'FAIL')
Write-Host "VANILLA MCP MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$output"
if ($failures.Count -ne 0) { throw "$($failures.Count) Vanilla MCP mapped-source target(s) failed." }
