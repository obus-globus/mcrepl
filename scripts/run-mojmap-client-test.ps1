[CmdletBinding()]
param(
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [ValidateSet('1.20.1', '1.21.4')]
    [string] $Version = '1.20.1',
    [string] $CliJava = $env:JAVA25_HOME
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$client = Join-Path $projectRoot ".clients\vanilla-$Version"
$game = Join-Path $client 'run'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapClientSnippet.java'
$openIntegratedSource = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapOpenIntegratedServerSnippet.java'
$integratedSource = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapIntegratedServerSnippet.java'

$Java = if ($Version -eq '1.21.4') { $Java21 } else { $Java17 }
if (Test-Path -LiteralPath $Java -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (Test-Path -LiteralPath $CliJava -PathType Container) { $CliJava = Join-Path $CliJava 'bin\java.exe' }
foreach ($required in @($Java, $CliJava, $jar, $source, $openIntegratedSource, $integratedSource,
        (Join-Path $client 'client.jar'),
        (Join-Path $client 'version.json'), (Join-Path $client 'classpath.txt'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Required $Version client fixture file is missing: $required"
    }
}

$metadata = Get-Content -LiteralPath (Join-Path $client 'version.json') -Raw | ConvertFrom-Json
$classpath = (Get-Content -LiteralPath (Join-Path $client 'classpath.txt')) -join [IO.Path]::PathSeparator
$natives = Join-Path $client 'natives'
$assets = Join-Path $client 'assets'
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

function Wait-ForClient([Diagnostics.Process] $Process, [string] $OutputLog) {
    $latestLog = Join-Path $game 'logs\latest.log'
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            $tail = ((Get-Content -LiteralPath $OutputLog -Tail 100 -ErrorAction SilentlyContinue) +
                (Get-Content -LiteralPath (Join-Path $logs 'client.err.log') -Tail 100 -ErrorAction SilentlyContinue)) -join "`n"
            throw "Client exited $($Process.ExitCode) before becoming ready.`n$tail"
        }
        $text = if (Test-Path -LiteralPath $latestLog) {
            Get-Content -LiteralPath $latestLog -Raw -ErrorAction SilentlyContinue
        } else {
            Get-Content -LiteralPath $OutputLog -Raw -ErrorAction SilentlyContinue
        }
        if ($text -match 'Backend library: LWJGL|OpenAL initialized|Setting user:') { return }
        Start-Sleep -Milliseconds 200
    }
    throw "Timed out waiting for the isolated $Version client runtime."
}

$arguments = @(
    '-Xms512m', '-Xmx2g',
    "-Djava.library.path=$(Join-Path $natives 'java')",
    "-Djna.tmpdir=$(Join-Path $natives 'jna')",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$(Join-Path $natives 'lwjgl')",
    "-Dio.netty.native.workdir=$(Join-Path $natives 'netty')",
    '-Dminecraft.launcher.brand=mcrepl', '-Dminecraft.launcher.version=0.2.0'
)
if ($null -ne $metadata.logging -and $null -ne $metadata.logging.client) {
    $arguments += "-Dlog4j.configurationFile=$(Join-Path $client $metadata.logging.client.file.id)"
}
$arguments += @(
    '-cp', $classpath, [string]$metadata.mainClass,
    '--username', 'mcREPL', '--version', $Version, '--gameDir', $game,
    '--assetsDir', $assets, '--assetIndex', [string]$metadata.assetIndex.id,
    '--uuid', '00000000000000000000000000000001', '--accessToken', '0',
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
    Wait-ForClient $process $stdout
    [void](Invoke-Cli @('attach', [string]$process.Id))

    $info = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    $expectedClientPlan = if ($Version -eq '1.21.4') {
        'client-vanilla-obfuscated-1.21.4-flk-t-v1'
    } else { 'client-vanilla-obfuscated-1.20.1-enn-s-v1' }
    $expectedServerPlan = if ($Version -eq '1.21.4') {
        'server-vanilla-obfuscated-1.21.4-y-to-a-v1'
    } else { 'server-vanilla-obfuscated-w-to-a-v1' }
    $expectedNamespace = "mojang-obf:${Version}:client"
    if (-not $info.minecraft -or $info.side -ne 'client' -or -not $info.instrumentation -or
        @($info.activationModes) -notcontains 'agentmain' -or -not $info.mainThread.clientMainAvailable -or
        $info.mainThread.clientHook.plan -ne $expectedClientPlan) {
        throw "Unexpected $Version client/hook state: $($info | ConvertTo-Json -Depth 8 -Compress)"
    }
    if ($info.target.minecraftVersion -ne $Version -or
        $info.target.minecraftVersionConfidence -ne 'hook-profile' -or
        $info.target.loader -ne 'vanilla' -or $info.target.runtimeNamespace -ne $expectedNamespace -or
        $info.target.distributionSide -ne 'client') {
        throw "Unexpected $Version target identity: $($info.target | ConvertTo-Json -Depth 6 -Compress)"
    }

    $mappedArguments = @('run', [string]$process.Id, $source, '--source-namespace=mojmap',
        "--minecraft=$Version", '--mode=client-main', '--verbose')
    $mappedOutput = Invoke-Cli $mappedArguments
    $mapped = (($mappedOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $mapped.ok -or $mapped.executionMode -ne 'client-main' -or
        $mapped.result -notlike 'mojmap-client;same=true;mode=client-main;thread=*') {
        throw "Mapped client source failed: $mappedOutput"
    }
    $offlineOutput = Invoke-Cli ($mappedArguments + '--offline')
    $offline = (($offlineOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $offline.ok -or $offline.result -ne $mapped.result) {
        throw "Offline mapped client source failed: $offlineOutput"
    }

    $openArguments = @('run', [string]$process.Id, $openIntegratedSource,
        '--source-namespace=mojmap', "--minecraft=$Version", '--mode=client-main', '--offline')
    $integratedState = $null
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    while ([DateTime]::UtcNow -lt $deadline) {
        $openOutput = Invoke-Cli $openArguments
        $integratedState = (($openOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
        if ($integratedState.ok -and @('integrated-server-started',
                'integrated-server-creating-scheduled') -contains $integratedState.result) { break }
        Start-Sleep -Milliseconds 250
    }
    if ($null -eq $integratedState -or @('integrated-server-started',
            'integrated-server-creating-scheduled') -notcontains $integratedState.result) {
        throw "Mapped client source did not schedule an integrated server: $openOutput"
    }

    $integratedInfo = $null
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    while ([DateTime]::UtcNow -lt $deadline) {
        $integratedInfo = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
        if ($integratedInfo.target.integratedServerRunning) { break }
        Start-Sleep -Milliseconds 100
    }
    if (-not $integratedInfo.target.integratedServerRunning -or
        -not $integratedInfo.mainThread.serverMainAvailable -or
        $integratedInfo.mainThread.ledger.plan -ne $expectedServerPlan) {
        throw "Integrated-server hook was not installed: $($integratedInfo | ConvertTo-Json -Depth 8 -Compress)"
    }

    $integratedOutput = Invoke-Cli @('run', [string]$process.Id, $integratedSource,
        '--source-namespace=mojmap', "--minecraft=$Version", '--mode=server-main', '--offline')
    $integrated = (($integratedOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $integrated.ok -or $integrated.executionMode -ne 'server-main' -or
        $integrated.result -notlike "mojmap-integrated;version=$Version;same=true;mode=server-main;thread=Server thread*") {
        throw "Mapped integrated-server source failed: $integratedOutput"
    }

    $integratedInfo = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    if (-not $integratedInfo.target.integratedServerRunning -or
        -not $integratedInfo.target.clientMainAvailable -or
        -not $integratedInfo.target.serverMainAvailable) {
        throw "Integrated-server runtime identity was not observed: $($integratedInfo.target | ConvertTo-Json -Depth 8 -Compress)"
    }

    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $jar).Hash
    [ordered]@{
        profile = "vanilla-client-$Version"
        activation = 'agent-only'
        sha256 = $hash
        info = $info
        mappedSourceExecution = $mapped
        mappedOfflineExecution = $offline
        integratedInfo = $integratedInfo
        integratedSourceExecution = $integrated
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $logs 'last-agent-only.json') -Encoding UTF8
    Write-Host "PASS: vanilla-client-$Version pid=$($process.Id)"
    Write-Host "mappedSource=$($mapped.result)"
    Write-Host "mappedOffline=$($offline.result)"
    Write-Host "mappedIntegrated=$($integrated.result)"
    Write-Host "SHA-256: $hash"

    $stop = (Invoke-Cli @('stop', [string]$process.Id)) | ConvertFrom-Json
    if (-not $stop.restorationVerified -or $stop.serverHook.state -ne 'stopped' -or
        -not $stop.serverHook.ledger.restored -or $stop.clientHook.state -ne 'stopped' -or
        -not $stop.clientHook.ledger.restored) {
        throw "Client/integrated-server hook restoration failed: $($stop | ConvertTo-Json -Depth 8 -Compress)"
    }
    $serviceStopped = $true
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw "Client exited after hook restoration with code $($process.ExitCode)." }
    Write-Host 'hookRestore=PASS (client and integrated-server bridge removal verified; client remained alive)'
}
finally {
    if ($null -ne $process -and -not $process.HasExited) {
        if (-not $serviceStopped) { try { [void](Invoke-Cli @('stop', [string]$process.Id)) } catch {} }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit()
    }
}
