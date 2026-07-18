[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Version,
    [Parameter(Mandatory = $true)] [string] $Java,
    [string] $CliJava = $env:JAVA25_HOME,
    [ValidateSet('agent-only', 'premain-only')]
    [string] $Activation = 'agent-only'
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$client = Join-Path $projectRoot ".clients\vanilla-$Version"
$game = Join-Path $client 'hook-run'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$snippet = Join-Path $projectRoot 'build\classes\java\testSnippet\spike\RawClientThreadSnippet.class'
if (Test-Path -LiteralPath $Java -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (Test-Path -LiteralPath $CliJava -PathType Container) { $CliJava = Join-Path $CliJava 'bin\java.exe' }
foreach ($required in @($Java, $CliJava, $jar, $snippet, (Join-Path $client 'client.jar'),
        (Join-Path $client 'version.json'), (Join-Path $client 'classpath.txt'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) { throw "Missing client hook fixture: $required" }
}

$metadata = Get-Content -LiteralPath (Join-Path $client 'version.json') -Raw | ConvertFrom-Json
$classpath = (Get-Content -LiteralPath (Join-Path $client 'classpath.txt')) -join [IO.Path]::PathSeparator
$natives = Join-Path $client 'natives'
$assetsPathFile = Join-Path $client 'assets-path.txt'
$assets = if (Test-Path -LiteralPath $assetsPathFile -PathType Leaf) {
    (Get-Content -LiteralPath $assetsPathFile -Raw).Trim()
} else {
    Join-Path $client 'assets'
}
if ([string]::IsNullOrWhiteSpace($assets) -or
    -not (Test-Path -LiteralPath (Join-Path $assets "indexes\$($metadata.assetIndex.id).json") -PathType Leaf)) {
    throw "Missing client asset index for Vanilla $Version under $assets"
}
$logs = Join-Path $game 'test-logs'
New-Item -ItemType Directory -Force -Path $game, $logs, (Join-Path $natives 'java'),
    (Join-Path $natives 'jna'), (Join-Path $natives 'lwjgl'), (Join-Path $natives 'netty') | Out-Null

function Invoke-Cli([string[]] $Arguments) {
    $output = & $CliJava -jar $jar @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mcREPL CLI failed ($LASTEXITCODE): $($Arguments -join ' ')`n$($output -join "`n")"
    }
    return ($output -join "`n")
}

function Wait-ForClient([Diagnostics.Process] $Process, [string] $OutputLog, [string] $ErrorLog) {
    $latestLog = Join-Path $game 'logs\latest.log'
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            $tail = ((Get-Content -LiteralPath $OutputLog -Tail 100 -ErrorAction SilentlyContinue) +
                (Get-Content -LiteralPath $ErrorLog -Tail 100 -ErrorAction SilentlyContinue)) -join "`n"
            throw "Client exited $($Process.ExitCode) before becoming ready.`n$tail"
        }
        $text = if (Test-Path -LiteralPath $latestLog) {
            Get-Content -LiteralPath $latestLog -Raw -ErrorAction SilentlyContinue
        } else {
            ((Get-Content -LiteralPath $OutputLog -Raw -ErrorAction SilentlyContinue) +
                (Get-Content -LiteralPath $ErrorLog -Raw -ErrorAction SilentlyContinue))
        }
        if ($text -match 'Backend library: LWJGL|OpenAL initialized|Setting user:') { return }
        Start-Sleep -Milliseconds 200
    }
    throw "Timed out waiting for the isolated Minecraft $Version client."
}

$arguments = @(
    '-Xms384m', '-Xmx1536m',
    "-Djava.library.path=$natives",
    "-Djna.tmpdir=$(Join-Path $natives 'jna')",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$(Join-Path $natives 'lwjgl')",
    "-Dio.netty.native.workdir=$(Join-Path $natives 'netty')",
    '-Dminecraft.launcher.brand=mcrepl', '-Dminecraft.launcher.version=0.2.0'
)
if ($null -ne $metadata.logging -and $null -ne $metadata.logging.client) {
    $arguments += "-Dlog4j.configurationFile=$(Join-Path $client $metadata.logging.client.file.id)"
}
if ($Activation -eq 'premain-only') { $arguments += "-javaagent:$jar=port=0" }
$arguments += @(
    '-cp', $classpath, [string]$metadata.mainClass,
    '--username', 'mcREPL', '--version', $Version, '--gameDir', $game,
    '--assetsDir', $assets, '--assetIndex', [string]$metadata.assetIndex.id,
    '--uuid', '00000000000000000000000000000001', '--accessToken', '0',
    '--userProperties', '{}',
    '--clientId', '0', '--xuid', '0', '--versionType', 'release',
    '--width', '854', '--height', '480'
)

$process = $null
$serviceStopped = $false
try {
    $stdout = Join-Path $logs 'client.out.log'
    $stderr = Join-Path $logs 'client.err.log'
    Remove-Item -LiteralPath $stdout, $stderr, (Join-Path $game 'logs\latest.log') -Force -ErrorAction SilentlyContinue
    $process = Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $game `
        -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    Wait-ForClient $process $stdout $stderr
    if ($Activation -eq 'agent-only') { [void](Invoke-Cli @('attach', [string]$process.Id)) }

    $execution = (Invoke-Cli @('exec-client', [string]$process.Id, $snippet,
        'spike.RawClientThreadSnippet')) | ConvertFrom-Json
    if (-not $execution.ok -or $execution.executionMode -ne 'client-main' -or
        $execution.result -notmatch '^client-main;current=(Client thread|Render thread|main);mode=client-main$') {
        throw "Client-main execution failed: $($execution | ConvertTo-Json -Depth 6 -Compress)"
    }
    $info = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    $requiredMode = if ($Activation -eq 'agent-only') { 'agentmain' } else { 'premain' }
    if (-not $info.minecraft -or $info.side -ne 'client' -or -not $info.instrumentation -or
        @($info.activationModes) -notcontains $requiredMode -or -not $info.mainThread.clientMainAvailable -or
        $info.mainThread.clientHook.state -ne 'installed' -or
        $info.mainThread.clientHook.plan -notlike 'client-vanilla-obfuscated-*') {
        throw "Unexpected client hook state: $($info | ConvertTo-Json -Depth 8 -Compress)"
    }

    $stop = (Invoke-Cli @('stop', [string]$process.Id)) | ConvertFrom-Json
    if (-not $stop.restorationVerified -or $stop.clientHook.state -ne 'stopped' -or
        -not $stop.clientHook.ledger.restored) {
        throw "Client hook restoration failed: $($stop | ConvertTo-Json -Depth 8 -Compress)"
    }
    $serviceStopped = $true
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw "Client exited after hook restoration with code $($process.ExitCode)." }
    [ordered]@{
        version = $Version
        activation = $Activation
        pid = $process.Id
        plan = $info.mainThread.clientHook.plan
        execution = $execution
        restoration = $stop
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath `
        (Join-Path $logs "last-$Activation.json") -Encoding UTF8
    Write-Host "PASS: vanilla-client-$Version activation=$Activation plan=$($info.mainThread.clientHook.plan)"
    Write-Host "clientMain=$($execution.result) hookRestore=PASS"
}
finally {
    if ($null -ne $process -and -not $process.HasExited) {
        if (-not $serviceStopped) { try { [void](Invoke-Cli @('stop', [string]$process.Id)) } catch {} }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit()
    }
}
