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

Write-Host 'Building and inspecting the universal Java 8 JAR...'
& $gradle --no-daemon -p $projectRoot clean prepareMcRepl inspectUniversalJar
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

$script:jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$targetClasses = Join-Path $projectRoot 'build\classes\java\testTarget'
$snippetClass = Join-Path $projectRoot 'build\classes\java\testSnippet\spike\HelloSnippet.class'
New-Item -ItemType Directory -Force -Path $results | Out-Null

$dynamic = $null
try {
    Write-Host 'Testing late dynamic attach to a JVM started with no agent arguments...'
    $out = Join-Path $results 'dynamic-target.out.log'
    $err = Join-Path $results 'dynamic-target.err.log'
    Remove-Item -LiteralPath $out, $err -Force -ErrorAction SilentlyContinue
    $dynamicArguments = @('-cp', $targetClasses,
        'dev.mcrepl.universal.fixture.SleepTarget', '120000')
    $dynamic = Start-Process -FilePath $java -ArgumentList $dynamicArguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError $err
    Wait-ForTarget $dynamic $out

    [void](Invoke-Cli @('attach', [string]$dynamic.Id))
    $dynamicInfo = (Invoke-Cli @('info', [string]$dynamic.Id)) | ConvertFrom-Json
    Assert-Mode $dynamicInfo 'agentmain'
    if (-not $dynamicInfo.instrumentation) { throw 'Dynamic target did not expose Instrumentation.' }

    $exec = (Invoke-Cli @('exec', [string]$dynamic.Id, $snippetClass,
        'spike.HelloSnippet')) | ConvertFrom-Json
    if (-not $exec.ok -or $exec.result -notlike 'hello-from-submitted-bytecode*') {
        throw "Unexpected dynamic execution result: $($exec | ConvertTo-Json -Compress)"
    }
}
finally {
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
        'spike.HelloSnippet')) | ConvertFrom-Json
    if (-not $exec.ok -or $exec.result -notlike 'hello-from-submitted-bytecode*') {
        throw "Unexpected premain execution result: $($exec | ConvertTo-Json -Compress)"
    }
}
finally {
    Stop-Target $premain
}

$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $script:jar).Hash
Write-Host "PASS: local agent test"
Write-Host "JAR:  $script:jar"
Write-Host "SHA-256: $hash"
