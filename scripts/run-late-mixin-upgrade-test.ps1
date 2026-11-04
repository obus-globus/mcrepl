param(
    [string]$Java = 'java',
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'build\libs\mcrepl.jar'
$targetClasses = Join-Path $root 'build\classes\java\testTarget'
$source = Join-Path $root 'src\testSource\java\fixture\LateMixinSnippet.java'
$failingSource = Join-Path $root 'src\testSource\java\fixture\FailingLateMixinSnippet.java'
$propertyProbe = Join-Path $root 'src\testSource\java\fixture\LateMixinPropertyProbe.java'
$failedPropertyProbe = Join-Path $root 'src\testSource\java\fixture\FailedLateMixinPropertyProbe.java'
$oneShotSource = Join-Path $root 'src\testSnippet\java\fixture\RuntimeSourceSnippet.java'
$target = $null

function Invoke-McRepl {
    param([string[]]$Arguments)
    $lines = @(& $Java -jar $jar @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {
        throw "mcREPL failed ($LASTEXITCODE): $($lines -join [Environment]::NewLine)"
    }
    $jsonLine = $lines | Where-Object { $_.ToString().TrimStart().StartsWith('{') } | Select-Object -Last 1
    if ($null -eq $jsonLine) {
        throw "mcREPL returned no JSON: $($lines -join [Environment]::NewLine)"
    }
    return $jsonLine.ToString() | ConvertFrom-Json
}

function Invoke-McReplFailure {
    param([string[]]$Arguments)
    $lines = @(& $Java -jar $jar @Arguments 2>&1)
    if ($LASTEXITCODE -eq 0) {
        throw "mcREPL unexpectedly succeeded: $($lines -join [Environment]::NewLine)"
    }
    return $lines -join [Environment]::NewLine
}

try {
    if (-not $SkipBuild) {
        & (Join-Path $root 'gradlew.bat') universalJar compileTestTargetJava
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }
    }
    if (-not (Test-Path -LiteralPath $jar)) { throw "missing $jar" }
    if (-not (Test-Path -LiteralPath $targetClasses)) { throw "missing $targetClasses" }

    $start = [System.Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $Java
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.ArgumentList.Add('-cp')
    $start.ArgumentList.Add($jar + [IO.Path]::PathSeparator + $targetClasses)
    $start.ArgumentList.Add('dev.mcrepl.universal.fixture.ModOnlyTarget')
    $start.ArgumentList.Add('60000')
    $target = [System.Diagnostics.Process]::Start($start)

    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    $startupLines = [Collections.Generic.List[string]]::new()
    $pidText = $null
    while ([DateTime]::UtcNow -lt $deadline -and -not $target.HasExited) {
        $readyRead = $target.StandardOutput.ReadLineAsync()
        $remaining = [Math]::Max(1, [int]($deadline - [DateTime]::UtcNow).TotalMilliseconds)
        if (-not $readyRead.Wait($remaining)) { break }
        $line = $readyRead.Result
        if ($null -eq $line) { break }
        $startupLines.Add($line)
        if ($line -match '^TARGET_READY pid=(\d+)$') {
            $pidText = $Matches[1]
            break
        }
    }
    if ($null -eq $pidText) {
        throw "timed out waiting for fixture target; stdout: $($startupLines -join [Environment]::NewLine)"
    }

    $before = Invoke-McRepl @('info', $pidText)
    if ($before.instrumentation -ne $false) {
        throw 'fixture unexpectedly started with Instrumentation'
    }

    $enabled = Invoke-McRepl @(
        'run', $pidText, $source,
        '--source-namespace=runtime',
        '--mode=async'
    )
    if ($enabled.result -notmatch '^\{status=staged,') {
        throw "first execution did not stage the hook: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ($enabled.installed -ne $true -or $enabled.installationIdentity -ne 'fixture.LateMixinSnippet') {
        throw "first execution did not commit the expected installation: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ($enabled.result -notmatch ';callsBefore=(\d+);callsAfter=(\d+)$') {
        throw "staged hook returned no pre-commit counters: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ([int]$Matches[2] -ne [int]$Matches[1]) {
        throw "staged hook dispatched before run committed: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    Start-Sleep -Milliseconds 200
    $enabledCalls = [int](Invoke-McRepl @(
        'run', $pidText, $propertyProbe,
        '--source-namespace=runtime',
        '--mode=async'
    )).result
    if ($enabledCalls -le 0) { throw 'committed hook did not dispatch after run returned' }

    $after = Invoke-McRepl @('info', $pidText)
    if ($after.instrumentation -ne $true) {
        throw 'mod-only fixture did not upgrade to Instrumentation'
    }
    if ($after.mixins.transactions -ne 1) {
        throw "expected one installed transaction, got $($after.mixins.transactions)"
    }

    $listed = Invoke-McRepl @('installed', $pidText)
    if ($listed.count -ne 1 -or $listed.installed[0].identity -ne 'fixture.LateMixinSnippet') {
        throw "installed did not list the resident REPL: $($listed | ConvertTo-Json -Compress -Depth 20)"
    }

    $conflict = Invoke-McReplFailure @(
        'run', $pidText, $source,
        '--source-namespace=runtime',
        '--mode=async'
    )
    if ($conflict -notmatch 'HTTP 409:' -or $conflict -notmatch 'already-installed') {
        throw "duplicate default run did not fail as an installed conflict: $conflict"
    }

    $disabled = Invoke-McRepl @('uninstall', $pidText, 'fixture.LateMixinSnippet')
    if ($disabled.status -ne 'uninstalled' -or $disabled.cleanupResult -notmatch '^cleanup=1;mode=async$') {
        throw "explicit uninstall did not run cleanup: $($disabled | ConvertTo-Json -Compress -Depth 20)"
    }
    $afterDisable = Invoke-McRepl @('info', $pidText)
    if ($afterDisable.mixins.transactions -ne 0 -or $afterDisable.installedRepls.count -ne 0) {
        throw "explicit uninstall left resident state: $($afterDisable | ConvertTo-Json -Compress -Depth 20)"
    }
    $disabledBefore = [int](Invoke-McRepl @(
        'run', $pidText, $propertyProbe,
        '--source-namespace=runtime',
        '--mode=async'
    )).result
    Start-Sleep -Milliseconds 200
    $disabledAfter = [int](Invoke-McRepl @(
        'run', $pidText, $propertyProbe,
        '--source-namespace=runtime',
        '--mode=async'
    )).result
    if ($disabledAfter -ne $disabledBefore) {
        throw "uninstalled hook continued dispatching: before=$disabledBefore after=$disabledAfter"
    }

    $failedRun = Invoke-McReplFailure @(
        'run', $pidText, $failingSource,
        '--source-namespace=runtime',
        '--mode=async'
    )
    if ($failedRun -notmatch 'intentional lifecycle rollback failure') {
        throw "intentional failed run did not report its cause: $failedRun"
    }
    $afterFailedRun = Invoke-McRepl @('info', $pidText)
    if ($afterFailedRun.mixins.transactions -ne 0 -or $afterFailedRun.installedRepls.count -ne 0) {
        throw "failed run was not rolled back: $($afterFailedRun | ConvertTo-Json -Compress -Depth 20)"
    }
    $failedPublished = (Invoke-McRepl @(
        'run', $pidText, $failedPropertyProbe,
        '--source-namespace=runtime',
        '--mode=async'
    )).result
    if ($failedPublished -ne 'false') {
        throw 'failed run briefly published its staged Mixin'
    }

    foreach ($attempt in 1..2) {
        $oneShot = Invoke-McRepl @(
            'run', $pidText, $oneShotSource,
            '--source-namespace=runtime',
            '--mode=async'
        )
        if ($oneShot.installed -ne $false -or $oneShot.result -ne 'runtime-source+sibling+nested;mode=async') {
            throw "one-shot attempt $attempt was unexpectedly retained: $($oneShot | ConvertTo-Json -Compress -Depth 20)"
        }
    }

    $reinstalled = Invoke-McRepl @(
        'run', $pidText, $source,
        '--source-namespace=runtime',
        '--mode=async'
    )
    if ($reinstalled.installed -ne $true) {
        throw "clean reinstall failed: $($reinstalled | ConvertTo-Json -Compress -Depth 20)"
    }

    $replaced = Invoke-McRepl @(
        'run', $pidText, $source,
        '--source-namespace=runtime',
        '--mode=async',
        '--replace'
    )
    if ($replaced.installed -ne $true -or $replaced.installationIdentity -ne 'fixture.LateMixinSnippet') {
        throw "--replace did not reinstall the resident REPL: $($replaced | ConvertTo-Json -Compress -Depth 20)"
    }

    $stopped = Invoke-McRepl @('stop', $pidText)
    if ($stopped.restorationVerified -ne $true -or $stopped.installedRepls.count -ne 0) {
        throw "stop did not verify restoration: $($stopped | ConvertTo-Json -Compress -Depth 20)"
    }
    Write-Host "PASS: mod-only upgrade, create-only/one-shot run, rollback, uninstall, replace, cleanup, and restoration pid=$pidText"
} finally {
    if ($null -ne $target -and -not $target.HasExited) {
        $target.Kill($true)
        $target.WaitForExit(5000) | Out-Null
    }
}
