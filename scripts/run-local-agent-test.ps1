[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$gradle = Join-Path $projectRoot 'gradlew.bat'
$java = (Get-Command java -ErrorAction Stop).Source
$results = Join-Path $projectRoot 'build\test-results'

function Wait-ForTarget([System.Diagnostics.Process] $Process, [string] $Log) {
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            throw "Target exited before becoming ready. Log: $Log"
        }
        if ((Test-Path -LiteralPath $Log) -and
            ((Get-Content -LiteralPath $Log -Raw -ErrorAction SilentlyContinue) -match 'TARGET_READY')) {
            return
        }
        Start-Sleep -Milliseconds 100
    }
    throw "Timed out waiting for target readiness. Log: $Log"
}

function Invoke-Cli([string[]] $Arguments) {
    $output = & $java -jar $script:jar @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mcREPL CLI failed ($LASTEXITCODE): $($Arguments -join ' ')`n$($output -join "`n")"
    }
    return ($output -join "`n")
}

function Assert-Mode($Info, [string] $Mode) {
    if (@($Info.activationModes) -notcontains $Mode) {
        throw "Expected activation mode '$Mode', got: $(@($Info.activationModes) -join ', ')"
    }
}

function Stop-Target([System.Diagnostics.Process] $Process) {
    if ($null -eq $Process) { return }
    if (-not $Process.HasExited) {
        try { [void](Invoke-Cli @('stop', [string]$Process.Id)) } catch { }
        Stop-Process -Id $Process.Id -Force -ErrorAction SilentlyContinue
        $Process.WaitForExit()
    }
}

function Stop-ServiceVerified([System.Diagnostics.Process] $Process) {
    $result = (Invoke-Cli @('stop', [string]$Process.Id)) | ConvertFrom-Json
    if (-not $result.restorationVerified) {
        throw "mcREPL stop did not verify restoration: $($result | ConvertTo-Json -Depth 8 -Compress)"
    }
}

Write-Host 'Building and inspecting the universal Java 8 JAR...'
& $gradle --no-daemon -p $projectRoot prepareMcRepl inspectUniversalJar
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

$script:jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$targetClasses = Join-Path $projectRoot 'build\classes\java\testTarget'
$snippetClass = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\HelloSnippet.class'
$blockingSnippets = @(
    @{ Class = 'fixture.BlockingSnippet'; File = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\BlockingSnippet.class' },
    @{ Class = 'fixture.BlockingSnippet$Second'; File = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\BlockingSnippet$Second.class' }
)
$sourceSnippet = Join-Path $projectRoot 'src\testSnippet\java\fixture\RuntimeSourceSnippet.java'
New-Item -ItemType Directory -Force -Path $results | Out-Null

$dynamic = $null
$blockingProcesses = @()
try {
    Write-Host 'Testing late dynamic attach to a JVM started with no agent arguments...'
    $out = Join-Path $results 'dynamic-target.out.log'
    $err = Join-Path $results 'dynamic-target.err.log'
    $targetTemp = Join-Path $results 'dynamic-target-temp'
    New-Item -ItemType Directory -Force -Path $targetTemp | Out-Null
    Remove-Item -LiteralPath $out, $err -Force -ErrorAction SilentlyContinue
    $dynamicArguments = @("-Djava.io.tmpdir=$targetTemp", '-cp', $targetClasses,
        'dev.mcrepl.universal.fixture.SleepTarget', '120000')
    $dynamic = Start-Process -FilePath $java -ArgumentList $dynamicArguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError $err
    Wait-ForTarget $dynamic $out

    [void](Invoke-Cli @('attach', [string]$dynamic.Id))
    $dynamicInfo = (Invoke-Cli @('info', [string]$dynamic.Id)) | ConvertFrom-Json
    Assert-Mode $dynamicInfo 'agentmain'
    if (-not $dynamicInfo.instrumentation) { throw 'Dynamic target did not expose Instrumentation.' }

    $exec = (Invoke-Cli @('exec', [string]$dynamic.Id, $snippetClass,
        'fixture.HelloSnippet')) | ConvertFrom-Json
    if (-not $exec.ok -or $exec.result -notlike 'hello-from-submitted-bytecode*') {
        throw "Unexpected dynamic execution result: $($exec | ConvertTo-Json -Compress)"
    }
    $sourceOutput = Invoke-Cli @('run', [string]$dynamic.Id, $sourceSnippet,
        '--source-namespace=runtime')
    $sourceExec = (($sourceOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $sourceExec.ok -or
        $sourceExec.result -ne 'runtime-source+sibling+nested;mode=async' -or
        [int]$sourceExec.classCount -ne 3) {
        throw "Unexpected source execution result: $sourceOutput"
    }
    $preparedArchive = Join-Path $results 'runtime-source-prepared.jar'
    Remove-Item -LiteralPath $preparedArchive -Force -ErrorAction SilentlyContinue
    $prepareOutput = Invoke-Cli @('prepare', [string]$dynamic.Id, $sourceSnippet,
        '--source-namespace=runtime', "--out=$preparedArchive")
    $prepared = (($prepareOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $prepared.ok -or [int]$prepared.classCount -ne 3 -or
        -not (Test-Path -LiteralPath $preparedArchive -PathType Leaf)) {
        throw "Unexpected prepare result: $prepareOutput"
    }
    $preparedExec = (Invoke-Cli @('exec', [string]$dynamic.Id, $preparedArchive,
        'fixture.RuntimeSourceSnippet')) | ConvertFrom-Json
    if (-not $preparedExec.ok -or
        $preparedExec.result -ne 'runtime-source+sibling+nested;mode=async' -or
        [int]$preparedExec.classCount -ne 3) {
        throw "Prepared archive execution failed: $($preparedExec | ConvertTo-Json -Compress)"
    }
    # Each execution is a lifecycle transaction keyed by its entry class, so the two concurrent
    # blocking submissions need distinct identities to occupy both execution workers.
    foreach ($index in 0..1) {
        $blockingOut = Join-Path $results "blocking-$index.out.log"
        $blockingErr = Join-Path $results "blocking-$index.err.log"
        Remove-Item -LiteralPath $blockingOut, $blockingErr -Force -ErrorAction SilentlyContinue
        $blockingProcesses += Start-Process -FilePath $java -ArgumentList @(
            '-jar', $script:jar, 'exec', [string]$dynamic.Id,
            "`"$($blockingSnippets[$index].File)`"", $blockingSnippets[$index].Class
        ) -PassThru -WindowStyle Hidden -RedirectStandardOutput $blockingOut -RedirectStandardError $blockingErr
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        $availability = (Invoke-Cli @('info', [string]$dynamic.Id)) | ConvertFrom-Json
        if ([int]$availability.service.executionActive -eq 2) { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    if ([int]$availability.service.executionActive -ne 2) {
        throw "Blocking snippets did not occupy both execution workers: $($availability | ConvertTo-Json -Depth 6 -Compress)"
    }
    # Stop must not tear the service down underneath in-flight executions: it reports a
    # restoration failure and keeps serving until the work finishes or the target exits.
    $refusedStop = @(& $java -jar $script:jar stop ([string]$dynamic.Id) 2>&1) -join "`n"
    if ($LASTEXITCODE -eq 0 -or $refusedStop -notmatch 'restore-failed; service remains available') {
        throw "stop did not refuse while executions were running: $refusedStop"
    }
    $stillServing = (Invoke-Cli @('info', [string]$dynamic.Id)) | ConvertFrom-Json
    if ([int]$stillServing.service.executionActive -ne 2) {
        throw "refused stop disturbed the running executions: $($stillServing | ConvertTo-Json -Depth 6 -Compress)"
    }
}
finally {
    foreach ($blocking in $blockingProcesses) {
        if (-not $blocking.HasExited) {
            if (-not $blocking.WaitForExit(5000)) { Stop-Process -Id $blocking.Id -Force -ErrorAction SilentlyContinue }
        }
    }
    Stop-Target $dynamic
}

$premain = $null
try {
    Write-Host 'Testing premain followed by attach into the same process...'
    $out = Join-Path $results 'premain-target.out.log'
    $err = Join-Path $results 'premain-target.err.log'
    Remove-Item -LiteralPath $out, $err -Force -ErrorAction SilentlyContinue
    $premainArguments = @("-javaagent:$script:jar=port=0", '-cp', $targetClasses,
        'dev.mcrepl.universal.fixture.SleepTarget', '120000')
    $premain = Start-Process -FilePath $java -ArgumentList $premainArguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError $err
    Wait-ForTarget $premain $out

    $before = (Invoke-Cli @('info', [string]$premain.Id)) | ConvertFrom-Json
    Assert-Mode $before 'premain'
    if (-not $before.instrumentation) { throw 'Premain target did not expose Instrumentation.' }
    $endpointBefore = "$($before.host):$($before.port)"

    [void](Invoke-Cli @('attach', [string]$premain.Id))
    $after = (Invoke-Cli @('info', [string]$premain.Id)) | ConvertFrom-Json
    Assert-Mode $after 'premain'
    Assert-Mode $after 'agentmain'
    if ("$($after.host):$($after.port)" -ne $endpointBefore) {
        throw 'A second activation replaced the existing endpoint instead of rendezvousing with it.'
    }

    $exec = (Invoke-Cli @('exec', [string]$premain.Id, $snippetClass,
        'fixture.HelloSnippet')) | ConvertFrom-Json
    if (-not $exec.ok -or $exec.result -notlike 'hello-from-submitted-bytecode*') {
        throw "Unexpected premain execution result: $($exec | ConvertTo-Json -Compress)"
    }
    Stop-ServiceVerified $premain
}
finally {
    Stop-Target $premain
}

$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $script:jar).Hash
Write-Host "PASS: local agent test"
Write-Host "JAR:  $script:jar"
Write-Host "SHA-256: $hash"
