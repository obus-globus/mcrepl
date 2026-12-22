[CmdletBinding()]
param(
    [string] $Java = $env:JAVA25_HOME,
    [string] $CliJava = $Java,
    [ValidateSet('agent-only', 'premain-only')]
    [string] $Activation = 'agent-only',
    [string] $Version = '26.4.1'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'JavaHome.ps1')
$projectRoot = Split-Path -Parent $PSScriptRoot
$client = Join-Path $projectRoot ".clients\vanilla-$Version"
$game = Join-Path $client 'run'
$jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$clientSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\ClientThreadSnippet.class'
$integratedSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\OpenIntegratedServerSnippet.class'
$serverSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\ServerThreadSnippet.class'
$helloSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\HelloSnippet.class'
$mappedClientSource = Join-Path $projectRoot 'src\testMappedSource\java\fixture\MojmapClientSnippet.java'
$mappedServerSource = Join-Path $projectRoot 'src\testMappedSource\java\fixture\MojmapIntegratedServerSnippet.java'

if (Test-Path -LiteralPath (Assert-JavaHome $Java 'Java' 'JAVA25_HOME') -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (Test-Path -LiteralPath (Assert-JavaHome $CliJava 'CliJava' 'JAVA25_HOME') -PathType Container) { $CliJava = Join-Path $CliJava 'bin\java.exe' }
foreach ($required in @($Java, $CliJava, $jar, (Join-Path $client 'client.jar'),
        (Join-Path $client 'version.json'), (Join-Path $client 'classpath.txt'), $clientSnippet,
        $integratedSnippet, $serverSnippet, $helloSnippet, $mappedClientSource, $mappedServerSource)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) { throw "Required client fixture file is missing: $required" }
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

function Wait-ForClientRuntime([Diagnostics.Process] $Process, [string] $OutputLog) {
    $latestLog = Join-Path $game 'logs\latest.log'
    $deadline = [DateTime]::UtcNow.AddMinutes(2)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            $tail = if (Test-Path -LiteralPath $OutputLog) { (Get-Content -LiteralPath $OutputLog -Tail 80) -join "`n" } else { '' }
            throw "Client exited $($Process.ExitCode) before its runtime was ready.`n$tail"
        }
        $text = if (Test-Path -LiteralPath $latestLog) {
            Get-Content -LiteralPath $latestLog -Raw -ErrorAction SilentlyContinue
        } elseif (Test-Path -LiteralPath $OutputLog) {
            Get-Content -LiteralPath $OutputLog -Raw -ErrorAction SilentlyContinue
        }
        if ($text -match 'Backend library: LWJGL|OpenAL initialized') { return }
        Start-Sleep -Milliseconds 200
    }
    throw 'Timed out waiting for the isolated client runtime.'
}

$arguments = @(
    '-Xms512m', '-Xmx2g',
    '--sun-misc-unsafe-memory-access=allow', '--enable-native-access=ALL-UNNAMED',
    "-Djava.library.path=$(Join-Path $natives 'java')",
    "-Djna.tmpdir=$(Join-Path $natives 'jna')",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$(Join-Path $natives 'lwjgl')",
    "-Dio.netty.native.workdir=$(Join-Path $natives 'netty')",
    '-Dminecraft.launcher.brand=mcrepl',
    '-Dminecraft.launcher.version=0.2.0'
)
if ($null -ne $metadata.logging -and $null -ne $metadata.logging.client) {
    $arguments += "-Dlog4j.configurationFile=$(Join-Path $client $metadata.logging.client.file.id)"
}
if ($Activation -eq 'premain-only') { $arguments += "-javaagent:$jar=port=0" }
$arguments += @(
    '-cp', $classpath, [string]$metadata.mainClass,
    '--username', 'mcREPL',
    '--version', $Version,
    '--gameDir', $game,
    '--assetsDir', $assets,
    '--assetIndex', [string]$metadata.assetIndex.id,
    '--uuid', '00000000000000000000000000000001',
    '--accessToken', '0',
    '--clientId', '0',
    '--xuid', '0',
    '--versionType', 'release',
    '--width', '854', '--height', '480'
)

$process = $null
$serviceStopped = $false
try {
    $stdout = Join-Path $logs 'client.out.log'
    $stderr = Join-Path $logs 'client.err.log'
    $latestLog = Join-Path $game 'logs\latest.log'
    Remove-Item -LiteralPath $stdout, $stderr, $latestLog -Force -ErrorAction SilentlyContinue
    $process = Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $game -PassThru `
        -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    Wait-ForClientRuntime $process $stdout
    if ($Activation -eq 'agent-only') { [void](Invoke-Cli @('attach', [string]$process.Id)) }

    $clientMain = (Invoke-Cli @('exec-client', [string]$process.Id, $clientSnippet,
        'fixture.ClientThreadSnippet')) | ConvertFrom-Json
    if (-not $clientMain.ok -or $clientMain.executionMode -ne 'client-main' -or
        $clientMain.result -notlike 'client-main;current=*;same=true;mode=client-main') {
        throw "Client-main execution failed: $($clientMain | ConvertTo-Json -Compress)"
    }
    $mappedClientArguments = @('run', [string]$process.Id, $mappedClientSource,
        '--source-namespace=mojmap', "--minecraft=$Version", '--mode=client-main')
    $mappedClientOutput = Invoke-Cli $mappedClientArguments
    $mappedClient = (($mappedClientOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $mappedClient.ok -or
        $mappedClient.result -notlike 'mojmap-client;same=true;mode=client-main;thread=*') {
        throw "Mapped client source failed: $mappedClientOutput"
    }
    $mappedClientOfflineOutput = Invoke-Cli ($mappedClientArguments + '--offline')
    $mappedClientOffline = (($mappedClientOfflineOutput -split "`n") | Select-Object -Last 1) |
        ConvertFrom-Json
    if (-not $mappedClientOffline.ok -or $mappedClientOffline.result -ne $mappedClient.result) {
        throw "Offline mapped client source failed: $mappedClientOfflineOutput"
    }

    $integratedState = $null
    $deadline = [DateTime]::UtcNow.AddMinutes(2)
    while ([DateTime]::UtcNow -lt $deadline) {
        $integratedState = (Invoke-Cli @('exec-client', [string]$process.Id, $integratedSnippet,
            'fixture.OpenIntegratedServerSnippet')) | ConvertFrom-Json
        if ($integratedState.ok -and $integratedState.result -eq 'integrated-server-started') { break }
        if (-not $integratedState.ok) {
            throw "Integrated-server startup failed: $($integratedState | ConvertTo-Json -Compress)"
        }
        Start-Sleep -Milliseconds 300
    }
    if ($null -eq $integratedState -or $integratedState.result -ne 'integrated-server-started') {
        throw "Timed out starting integrated server: $($integratedState | ConvertTo-Json -Compress)"
    }
    $serverMain = (Invoke-Cli @('exec-server', [string]$process.Id, $serverSnippet,
        'fixture.ServerThreadSnippet')) | ConvertFrom-Json
    if (-not $serverMain.ok -or $serverMain.executionMode -ne 'server-main' -or
        $serverMain.result -notlike 'server-main;current=*;expected=*;same=true;mode=server-main') {
        throw "Integrated server-main execution failed: $($serverMain | ConvertTo-Json -Compress)"
    }
    $mappedServerArguments = @('run', [string]$process.Id, $mappedServerSource,
        '--source-namespace=mojmap', "--minecraft=$Version", '--mode=server-main')
    $mappedServerOutput = Invoke-Cli $mappedServerArguments
    $mappedServer = (($mappedServerOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
    if (-not $mappedServer.ok -or
        $mappedServer.result -notlike "mojmap-integrated;version=$Version;same=true;mode=server-main;thread=Server thread*") {
        throw "Mapped integrated-server source failed: $mappedServerOutput"
    }
    $mappedServerOfflineOutput = Invoke-Cli ($mappedServerArguments + '--offline')
    $mappedServerOffline = (($mappedServerOfflineOutput -split "`n") | Select-Object -Last 1) |
        ConvertFrom-Json
    if (-not $mappedServerOffline.ok -or $mappedServerOffline.result -ne $mappedServer.result) {
        throw "Offline mapped integrated-server source failed: $mappedServerOfflineOutput"
    }
    $hello = (Invoke-Cli @('exec', [string]$process.Id, $helloSnippet, 'fixture.HelloSnippet')) | ConvertFrom-Json
    $info = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    $requiredMode = if ($Activation -eq 'agent-only') { 'agentmain' } else { 'premain' }
    if ($info.side -ne 'client' -or -not $info.instrumentation -or
        @($info.activationModes) -notcontains $requiredMode -or -not $info.mainThread.clientMainAvailable -or
        -not $info.mainThread.serverMainAvailable) {
        throw "Unexpected client state: $($info | ConvertTo-Json -Depth 8 -Compress)"
    }
    if ($info.target.minecraftVersion -ne $Version -or
        $info.target.minecraftVersionConfidence -ne 'authoritative' -or
        $info.target.loader -ne 'vanilla' -or $info.target.runtimeNamespace -ne 'mojmap' -or
        $info.target.distributionSide -ne 'client' -or -not $info.target.integratedServerRunning -or
        -not $info.target.clientMainAvailable -or -not $info.target.serverMainAvailable) {
        throw "Unexpected target identity/lane state: $($info.target | ConvertTo-Json -Depth 6 -Compress)"
    }

    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $jar).Hash
    [ordered]@{
        profile = "vanilla-client-$Version"
        activation = $Activation
        sha256 = $hash
        info = $info
        helloExecution = $hello
        clientMainExecution = $clientMain
        mappedClientExecution = $mappedClient
        mappedClientOfflineExecution = $mappedClientOffline
        integratedServerState = $integratedState
        serverMainExecution = $serverMain
        mappedIntegratedServerExecution = $mappedServer
        mappedIntegratedServerOfflineExecution = $mappedServerOffline
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $logs "last-$Activation.json") -Encoding UTF8
    Write-Host "PASS: vanilla-client-$Version activation=$Activation pid=$($process.Id)"
    Write-Host "clientMain=$($clientMain.result)"
    Write-Host "mappedClient=$($mappedClient.result)"
    Write-Host "serverMain=$($serverMain.result)"
    Write-Host "mappedIntegrated=$($mappedServer.result)"
    Write-Host "SHA-256: $hash"

    $stopResult = (Invoke-Cli @('stop', [string]$process.Id)) | ConvertFrom-Json
    if (-not $stopResult.restorationVerified -or $stopResult.clientHook.state -ne 'stopped' -or
        $stopResult.serverHook.state -ne 'stopped' -or -not $stopResult.clientHook.ledger.restored -or
        -not $stopResult.serverHook.ledger.restored) {
        throw "Client/integrated-server hook bytes were not verified after restoration: $($stopResult | ConvertTo-Json -Depth 8 -Compress)"
    }
    $stopResult | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath `
        (Join-Path $logs "last-$Activation-stop.json") -Encoding UTF8
    $serviceStopped = $true
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw "Client exited after mcREPL stop with code $($process.ExitCode)." }
    Write-Host 'hookRestore=PASS (both bridge removals verified and client remained alive)'
}
finally {
    if ($null -ne $process -and -not $process.HasExited) {
        if (-not $serviceStopped) { try { [void](Invoke-Cli @('stop', [string]$process.Id)) } catch {} }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit()
    }
}
