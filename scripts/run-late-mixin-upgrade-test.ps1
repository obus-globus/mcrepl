param(
    [string]$Java = 'java',
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'build\libs\mcrepl.jar'
$targetClasses = Join-Path $root 'build\classes\java\testTarget'
$source = Join-Path $root 'src\testSource\java\spike\LateMixinSnippet.java'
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
    if ($enabled.result -notmatch '^\{status=enabled,') {
        throw "first execution did not enable the hook: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ($enabled.result -notmatch ';callsBefore=(\d+);callsAfter=(\d+)$') {
        throw "installed hook returned no dispatch counters: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }
    $enabledBefore = [int]$Matches[1]
    $enabledAfter = [int]$Matches[2]
    if ($enabledAfter -le $enabledBefore) {
        throw "installed hook did not dispatch: $($enabled | ConvertTo-Json -Compress -Depth 20)"
    }

    $after = Invoke-McRepl @('info', $pidText)
    if ($after.instrumentation -ne $true) {
        throw 'mod-only fixture did not upgrade to Instrumentation'
    }
    if ($after.mixins.transactions -ne 1) {
        throw "expected one installed transaction, got $($after.mixins.transactions)"
    }

    $disabled = Invoke-McRepl @(
        'run', $pidText, $source,
        '--source-namespace=runtime',
        '--mode=async'
    )
    if ($disabled.result -notmatch '^\{status=disabled,') {
        throw "second execution did not disable the hook: $($disabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ($disabled.result -notmatch ';callsBefore=(\d+);callsAfter=(\d+)$') {
        throw "disabled hook returned no dispatch counters: $($disabled | ConvertTo-Json -Compress -Depth 20)"
    }
    if ([int]$Matches[2] -ne [int]$Matches[1]) {
        throw "disabled hook continued dispatching: $($disabled | ConvertTo-Json -Compress -Depth 20)"
    }

    $stopped = Invoke-McRepl @('stop', $pidText)
    if ($stopped.restorationVerified -ne $true) {
        throw "stop did not verify restoration: $($stopped | ConvertTo-Json -Compress -Depth 20)"
    }
    Write-Host "PASS: mod-only auto-upgrade, post-load dispatch, toggle removal, and restoration pid=$pidText"
} finally {
    if ($null -ne $target -and -not $target.HasExited) {
        $target.Kill($true)
        $target.WaitForExit(5000) | Out-Null
    }
}
