[CmdletBinding()]
param(
    [ValidateSet('forge', 'neoforge')]
    [string] $Loader = 'forge',
    [string[]] $MinecraftVersion,
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $ForgeJava8 = $Java8,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $Java25,
    [ValidateSet('agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod')]
    [string[]] $Activation = @(
        'agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod'),
    [switch] $SkipSetup,
    [switch] $Resume,
    [switch] $PlanOnly
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
$report = Join-Path $projectRoot "build\test-results\${Loader}-client-release-matrix.json"
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$targets = @($matrix.combinations | Where-Object {
    $_.loader -eq $Loader -and
    (($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) -or
        $MinecraftVersion -contains $_.minecraftVersion)
})
if ($targets.Count -eq 0) { throw "No generated $Loader client targets match the requested versions." }

if ($PlanOnly) {
    $plan = Join-Path $projectRoot "build\reports\${Loader}-client-release-plan.json"
    $cases = foreach ($target in $targets) {
        foreach ($mode in $Activation) {
            [ordered]@{
                profile = "${Loader}-client-$($target.minecraftVersion)"
                minecraftVersion = [string]$target.minecraftVersion
                loaderVersion = [string]$target.loaderVersion
                activation = $mode
            }
        }
    }
    [ordered]@{
        schema = 1
        loader = $Loader
        generatedTargetCount = @($matrix.combinations | Where-Object loader -eq $Loader).Count
        selectedTargetCount = $targets.Count
        activations = @($Activation)
        caseCount = @($cases).Count
        cases = @($cases)
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $plan -Encoding UTF8
    Write-Host "$($Loader.ToUpperInvariant()) CLIENT PLAN: targets=$($targets.Count) cases=$(@($cases).Count) report=$plan"
    return
}

if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Build mcREPL first: $jar" }
$jarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
function Select-Java([string] $Version) {
    if ($Version -match '^26\.') { return $Java25 }
    $parts = $Version.Split('.')
    $minor = [int]$parts[1]
    $patch = if ($parts.Count -gt 2) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) { return $Java21 }
    if ($minor -ge 17) { return $Java17 }
    if ($Loader -eq 'forge') { return $ForgeJava8 }
    return $Java8
}

$resolvedCliJava = if (Test-Path -LiteralPath $CliJava -PathType Container) {
    Join-Path $CliJava 'bin\java.exe'
} else { $CliJava }
if (-not (Test-Path -LiteralPath $resolvedCliJava -PathType Leaf)) {
    throw "CLI Java executable not found: $resolvedCliJava"
}
$catalogText = & $resolvedCliJava -jar $jar mappings status "--loader=$Loader" --offline
if ($LASTEXITCODE -ne 0) { throw "Could not read the offline $Loader mapping catalog." }
$catalog = ($catalogText -join "`n") | ConvertFrom-Json
$mappingProfiles = @{}
foreach ($mappingProfile in @($catalog.profiles)) {
    $catalogLoader = if (-not [string]::IsNullOrWhiteSpace(
        [string]$mappingProfile.certifiedLoaderVersion)) {
        [string]$mappingProfile.certifiedLoaderVersion
    } else { [string]$mappingProfile.loaderVersion }
    $mappingProfiles["$($mappingProfile.minecraftVersion)|$catalogLoader"] = $mappingProfile
}
function Resolve-MappedSnippet($Target) {
    $version = [string]$Target.minecraftVersion
    $mappingProfile = $mappingProfiles["$version|$($Target.loaderVersion)"]
    if ($null -eq $mappingProfile) {
        if ($Loader -eq 'neoforge') {
            # Modern NeoForge runs Mojmap names directly. The provider authenticates the target's
            # exact Minecraft version and runtime namespace at execution time, so a newly published
            # beta Loader for a stable Minecraft release does not require a hard-coded catalog row.
            return [pscustomobject]@{
                Namespace = 'mojmap'
                Source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapClientClassSnippet.java'
                Expected = 'mojmap-client=class-present;mode=client-main'
            }
        }
        throw "No exact $Loader client mapping profile for Minecraft $version / Loader $($Target.loaderVersion)."
    }
    $namespace = if ($null -ne $mappingProfile.sourceNamespaces) {
        [string]@($mappingProfile.sourceNamespaces)[0]
    } else { [string]$mappingProfile.sourceNamespace }
    if ($namespace -eq 'mojmap') {
        return [pscustomobject]@{
            Namespace = 'mojmap'
            Source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapClientClassSnippet.java'
            Expected = 'mojmap-client=class-present;mode=client-main'
        }
    }
    if ($namespace -ne 'mcp') { throw "Unsupported $Loader client source namespace: $namespace" }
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
        Namespace = 'mcp'
        Source = Join-Path $projectRoot "src\testMappedSource\java\spike\$file"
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
            $resumePass["$($result.profile)|$($result.loaderVersion)|$($result.activation)"] = $result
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
        loader = $Loader
        generatedTargetCount = @($matrix.combinations | Where-Object loader -eq $Loader).Count
        selectedTargetCount = $targets.Count
        activations = @($Activation)
        plannedCaseCount = $targets.Count * $Activation.Count
        results = $results
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $report -Force
}

foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $profile = "${Loader}-client-$version"
    $mapped = Resolve-MappedSnippet $target
    $provisionError = $null
    $missingModes = @($Activation | Where-Object {
        -not $resumePass.ContainsKey("$profile|$($target.loaderVersion)|$_")
    })
    if (-not $SkipSetup -and $missingModes.Count -ne 0) {
        try {
            & (Join-Path $PSScriptRoot 'setup-forge-client.ps1') `
                -Loader $Loader -Version $version -LoaderVersion ([string]$target.loaderVersion) `
                -ArtifactVersion ([string]$target.artifactVersion) -Java (Select-Java $version) `
                -InstallerJava $CliJava -IncludeAssets
        } catch {
            $provisionError = $_.Exception.Message
            Write-Error -ErrorAction Continue "$profile provisioning failed: $provisionError"
        }
    }
    foreach ($mode in $Activation) {
        $key = "$profile|$($target.loaderVersion)|$mode"
        if ($resumePass.ContainsKey($key)) {
            $results += $resumePass[$key]
            Write-Host "RESUME PASS: $profile / $mode"
            Write-MatrixReport $false
            continue
        }
        $started = [DateTime]::UtcNow
        $errorText = $provisionError
        if ($null -eq $errorText) {
            try {
                & (Join-Path $PSScriptRoot 'run-vanilla-client-hook-test.ps1') `
                    -Loader $Loader -Version $version -Java (Select-Java $version) `
                    -CliJava $CliJava -Activation $mode -MappedSource $mapped.Source `
                    -MappedSourceNamespace $mapped.Namespace `
                    -MappedExpectedResult $mapped.Expected -MappedVerifyOffline
            } catch {
                $errorText = $_.Exception.Message
                Write-Error -ErrorAction Continue "$profile / $mode failed: $errorText"
            }
        }
        $results += [pscustomobject][ordered]@{
            profile = $profile
            minecraftVersion = $version
            loaderVersion = [string]$target.loaderVersion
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
Write-Host "$($Loader.ToUpperInvariant()) CLIENT MATRIX: pass=$($results.Count - $failures.Count) fail=$($failures.Count) report=$report"
if ($failures.Count -ne 0) { throw "$($failures.Count) $Loader client release/activation case(s) failed." }
