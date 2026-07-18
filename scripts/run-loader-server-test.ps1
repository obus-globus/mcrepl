[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $Profile,
    [Parameter(Mandatory = $true)]
    [string] $Java,
    [string] $CliJava = (Get-Command java -ErrorAction Stop).Source,
    [ValidateSet('mod-then-agent', 'mod-only', 'agent-only', 'premain-only', 'premain-plus-mod')]
    [string] $Activation = 'mod-then-agent',
    [switch] $ExpectServerMain,
    [string] $MappedSource,
    [string] $MappedSourceNamespace = 'mojmap',
    [string] $MappedMinecraftVersion,
    [string] $MappedExpectedResult,
    [switch] $MappedVerifyOffline
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$server = Join-Path (Join-Path $projectRoot '.servers') $Profile
$script:jar = Join-Path $projectRoot 'build\libs\mcrepl.jar'
$gameSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\spike\GameVisibilitySnippet.class'
$helloSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\spike\HelloSnippet.class'
$serverThreadSnippet = Join-Path $projectRoot 'build\classes\java\testSnippet\spike\ServerThreadSnippet.class'
$sourceSnippet = Join-Path $projectRoot 'src\testSnippet\java\spike\RuntimeSourceSnippet.java'

if (Test-Path -LiteralPath $Java -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (-not (Test-Path -LiteralPath $Java -PathType Leaf)) { throw "Java executable not found: $Java" }
if (Test-Path -LiteralPath $CliJava -PathType Container) { $CliJava = Join-Path $CliJava 'bin\java.exe' }
if (-not (Test-Path -LiteralPath $CliJava -PathType Leaf)) { throw "CLI Java executable not found: $CliJava" }
if (-not (Test-Path -LiteralPath $script:jar -PathType Leaf)) {
    throw 'Build the project first: .\gradlew.bat prepareMcRepl inspectUniversalJar'
}
if (-not (Test-Path -LiteralPath $server -PathType Container)) {
    throw "Server is not provisioned: $server. Run setup-loader-servers.ps1 first."
}

$serverFull = [IO.Path]::GetFullPath($server).TrimEnd([IO.Path]::DirectorySeparatorChar)
$world = [IO.Path]::GetFullPath((Join-Path $server 'mcrepl-test-world'))
if (-not $world.StartsWith($serverFull + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Refusing to clean a world outside the isolated server: $world"
}
Remove-Item -LiteralPath $world -Recurse -Force -ErrorAction SilentlyContinue
$propertiesFile = Join-Path $server 'server.properties'
if (Test-Path -LiteralPath $propertiesFile) {
    $properties = Get-Content -LiteralPath $propertiesFile
    $properties = @($properties | Where-Object { $_ -notmatch '^level-name=' }) + 'level-name=mcrepl-test-world'
    $properties | Set-Content -LiteralPath $propertiesFile -Encoding ASCII
}

$isVanilla = $Profile.StartsWith('vanilla')
$isFabric = $Profile.StartsWith('fabric') -or $Profile.StartsWith('legacy-fabric')
$isNeoForge = $Profile.StartsWith('neoforge')
$usesPremain = $Activation -eq 'premain-only' -or $Activation -eq 'premain-plus-mod'
$usesMod = $Activation -eq 'mod-then-agent' -or $Activation -eq 'mod-only' -or
    $Activation -eq 'premain-plus-mod'
if ($isVanilla -and $usesMod) {
    throw 'Vanilla has no mod entrypoint; use -Activation agent-only or premain-only.'
}
$expectedLoader = if ($isFabric) { 'fabric' } elseif ($isVanilla) { 'none' }
    elseif ($isNeoForge) { 'neoforge' } else { 'forge' }
$expectedMode = "$expectedLoader-mod"
$mods = Join-Path $server 'mods'
$installedJar = Join-Path $mods 'mcrepl.jar'
$legacyInstalledJar = Join-Path $mods 'universal-mcrepl-spike.jar'
$logs = Join-Path $server 'test-logs'
New-Item -ItemType Directory -Force -Path $mods, $logs | Out-Null
if ($usesMod) {
    Remove-Item -LiteralPath $legacyInstalledJar -Force -ErrorAction SilentlyContinue
    Copy-Item -LiteralPath $script:jar -Destination $installedJar -Force
} else {
    Remove-Item -LiteralPath $installedJar -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $legacyInstalledJar -Force -ErrorAction SilentlyContinue
}

function Invoke-Cli([string[]] $Arguments) {
    $output = & $CliJava -jar $script:jar @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mcREPL CLI failed ($LASTEXITCODE): $($Arguments -join ' ')`n$($output -join "`n")"
    }
    return ($output -join "`n")
}

function Wait-ForActivation([System.Diagnostics.Process] $Process) {
    $discovery = Join-Path (Join-Path ([IO.Path]::GetTempPath()) 'mcrepl') "$($Process.Id).properties"
    $deadline = [DateTime]::UtcNow.AddMinutes(2)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) { throw "Server exited $($Process.ExitCode) before mcREPL activation." }
        if (Test-Path -LiteralPath $discovery -PathType Leaf) { return }
        Start-Sleep -Milliseconds 200
    }
    throw "Timed out waiting for discovery file: $discovery"
}

function Wait-ForServerReady([System.Diagnostics.Process] $Process, [string] $Log) {
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) { throw "Server exited $($Process.ExitCode) before becoming ready." }
        if ((Test-Path -LiteralPath $Log) -and
            ((Get-Content -LiteralPath $Log -Raw -ErrorAction SilentlyContinue) -match 'Done \(.+\)!')) {
            return
        }
        Start-Sleep -Milliseconds 200
    }
    throw "Timed out waiting for the server-ready message in $Log"
}

$launchFile = Join-Path $server 'mcrepl-launch.json'
$arguments = if (Test-Path -LiteralPath $launchFile -PathType Leaf) {
    $launch = Get-Content -LiteralPath $launchFile -Raw | ConvertFrom-Json
    if ([int]$launch.schema -ne 1 -or $launch.loader -ne $expectedLoader -or
        @($launch.arguments).Count -eq 0) {
        throw "Invalid launch metadata: $($launch | ConvertTo-Json -Compress)"
    }
    @('-Xms512m', '-Xmx2g') + @($launch.arguments | ForEach-Object { [string]$_ })
}
elseif ($isVanilla) {
    @('-Xms512m', '-Xmx2g', '-jar', 'server.jar', 'nogui')
}
elseif ($isFabric) {
    @('-Xms512m', '-Xmx2g', '-jar', 'fabric-server-launch.jar', 'nogui')
}
elseif ($Profile -eq 'forge-26.2') {
    @('-Xms512m', '-Xmx2g', '@user_jvm_args.txt',
        '@libraries/net/minecraftforge/forge/26.2-65.0.4/win_args.txt', 'nogui')
}
elseif ($Profile -eq 'forge-1.20.1') {
    @('-Xms512m', '-Xmx2g', '@user_jvm_args.txt',
        '@libraries/net/minecraftforge/forge/1.20.1-47.4.2/win_args.txt', 'nogui')
}
elseif ($Profile -eq 'forge-1.16.5') {
    @('-Xms512m', '-Xmx2g', '-jar', 'forge-1.16.5-36.2.42.jar', 'nogui')
}
elseif ($Profile -eq 'forge-1.13.2') {
    @('-Xms512m', '-Xmx2g', '-jar', 'forge-1.13.2-25.0.223.jar', 'nogui')
}
elseif ($Profile -eq 'forge-1.12.2') {
    @('-Xms512m', '-Xmx2g', '-jar', 'forge-1.12.2-14.23.5.2859.jar', 'nogui')
}
elseif ($Profile -eq 'forge-1.8.9') {
    @('-Xms512m', '-Xmx2g', '-jar', 'forge-1.8.9-11.15.1.2318-1.8.9-universal.jar', 'nogui')
}
else {
    @('-Xms512m', '-Xmx2g', '-jar', 'forge-1.7.10-10.13.4.1614-1.7.10-universal.jar', 'nogui')
}
if ($usesPremain) {
    $agentJar = if ($usesMod) { $installedJar } else { $script:jar }
    $arguments = @("-javaagent:$agentJar=port=0") + $arguments
}

$process = $null
$serviceStopped = $false
try {
    $stdout = Join-Path $logs 'server.out.log'
    $stderr = Join-Path $logs 'server.err.log'
    Remove-Item -LiteralPath $stdout, $stderr -Force -ErrorAction SilentlyContinue
    $process = Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $server -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    $before = $null
    if ($usesPremain) {
        Wait-ForActivation $process
        $before = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
        if (@($before.activationModes) -notcontains 'premain' -or -not $before.instrumentation) {
            throw "Unexpected premain state: $($before | ConvertTo-Json -Compress)"
        }
        $endpoint = $before.endpoint
        Wait-ForServerReady $process $stdout
    }
    elseif ($Activation -eq 'mod-then-agent') {
        Wait-ForActivation $process
        $before = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
        if ($before.loader -ne $expectedLoader -or $before.side -ne 'server') {
            throw "Unexpected environment: loader=$($before.loader), side=$($before.side)"
        }
        if (@($before.activationModes) -notcontains $expectedMode -or $before.instrumentation) {
            throw "Unexpected mod-first state: $($before | ConvertTo-Json -Compress)"
        }
        $endpoint = $before.endpoint
    }
    elseif ($Activation -eq 'mod-only') {
        Wait-ForActivation $process
        $before = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
        if ($before.loader -ne $expectedLoader -or $before.side -ne 'server') {
            throw "Unexpected environment: loader=$($before.loader), side=$($before.side)"
        }
        if (@($before.activationModes) -notcontains $expectedMode -or $before.instrumentation) {
            throw "Unexpected mod-only state: $($before | ConvertTo-Json -Compress)"
        }
        $endpoint = $before.endpoint
        Wait-ForServerReady $process $stdout
    }
    else {
        Wait-ForServerReady $process $stdout
        [void](Invoke-Cli @('attach', [string]$process.Id))
        $endpoint = $null
    }

    if ($Activation -eq 'mod-then-agent') { [void](Invoke-Cli @('attach', [string]$process.Id)) }
    Wait-ForServerReady $process $stdout
    $after = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    $requiredAgentMode = if ($Activation -eq 'mod-only') { $null } elseif ($usesPremain) { 'premain' } else { 'agentmain' }
    $expectedInstrumentation = $Activation -ne 'mod-only'
    if ($after.loader -ne $expectedLoader -or $after.side -ne 'server' -or
        ([bool]$after.instrumentation -ne $expectedInstrumentation) -or
        ($null -ne $requiredAgentMode -and @($after.activationModes) -notcontains $requiredAgentMode) -or
        ($usesMod -and @($after.activationModes) -notcontains $expectedMode) -or
        ($null -ne $endpoint -and $after.endpoint -ne $endpoint)) {
        throw "Activation did not reach the expected final state: $($after | ConvertTo-Json -Compress)"
    }
    $game = (Invoke-Cli @('exec', [string]$process.Id, $gameSnippet,
        'spike.GameVisibilitySnippet')) | ConvertFrom-Json
    if (-not $game.ok -or $game.result -notlike 'net.minecraft.server.MinecraftServer via *') {
        throw "Game-loader execution failed: $($game | ConvertTo-Json -Compress)"
    }

    $hello = (Invoke-Cli @('exec', [string]$process.Id, $helloSnippet,
        'spike.HelloSnippet')) | ConvertFrom-Json
    if (-not $hello.ok -or $hello.result -notlike 'hello-from-submitted-bytecode*') {
        throw "Submitted-bytecode execution failed: $($hello | ConvertTo-Json -Compress)"
    }

    $serverMain = $null
    $sourceExecution = $null
    $mappedSourceExecution = $null
    $mappedOfflineExecution = $null
    if ($isVanilla -or $ExpectServerMain) {
        $serverMain = (Invoke-Cli @('exec-server', [string]$process.Id, $serverThreadSnippet,
            'spike.ServerThreadSnippet')) | ConvertFrom-Json
        if (-not $serverMain.ok -or $serverMain.executionMode -ne 'server-main' -or
            $serverMain.result -notlike 'server-main;current=*;expected=*;same=true;mode=server-main') {
            throw "Server-main execution failed: $($serverMain | ConvertTo-Json -Compress)"
        }
        $sourceOutput = Invoke-Cli @('run', [string]$process.Id, $sourceSnippet,
            '--source-namespace=runtime', '--mode=server-main')
        $sourceExecution = (($sourceOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
        if (-not $sourceExecution.ok -or
            $sourceExecution.result -ne 'runtime-source+sibling+nested;mode=server-main' -or
            [int]$sourceExecution.classCount -ne 3) {
            throw "Source execution failed: $sourceOutput"
        }
        if ($MappedSource) {
            $mappedArguments = @('run', [string]$process.Id, $MappedSource,
                "--source-namespace=$MappedSourceNamespace", '--mode=server-main', '--verbose')
            if ($MappedMinecraftVersion) { $mappedArguments += "--minecraft=$MappedMinecraftVersion" }
            $mappedOutput = Invoke-Cli $mappedArguments
            $mappedSourceExecution = (($mappedOutput -split "`n") | Select-Object -Last 1) | ConvertFrom-Json
            if (-not $mappedSourceExecution.ok -or
                ($MappedExpectedResult -and $mappedSourceExecution.result -ne $MappedExpectedResult)) {
                throw "Mapped source execution failed: $mappedOutput"
            }
            if ($MappedVerifyOffline) {
                $offlineOutput = Invoke-Cli ($mappedArguments + '--offline')
                $mappedOfflineExecution = (($offlineOutput -split "`n") | Select-Object -Last 1) |
                    ConvertFrom-Json
                if (-not $mappedOfflineExecution.ok -or
                    $mappedOfflineExecution.result -ne $mappedSourceExecution.result) {
                    throw "Offline mapped source execution failed: $offlineOutput"
                }
            }
        }
    }

    $sourceHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $script:jar).Hash
    if ($usesMod) {
        $installedHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $installedJar).Hash
        if ($sourceHash -ne $installedHash) { throw 'Installed JAR differs from the CLI/agent JAR.' }
    }
    [ordered]@{
        profile = $Profile
        activation = $Activation
        sha256 = $sourceHash
        beforeAttach = $before
        gameExecution = $game
        afterAttach = $after
        helloExecution = $hello
        serverMainExecution = $serverMain
        sourceExecution = $sourceExecution
        mappedSourceExecution = $mappedSourceExecution
        mappedOfflineExecution = $mappedOfflineExecution
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $logs "last-$Activation.json") -Encoding UTF8
    Write-Host "PASS: $Profile activation=$Activation pid=$($process.Id)"
    Write-Host "game=$($game.result)"
    Write-Host "modes=$(@($after.activationModes) -join ',') instrumentation=$($after.instrumentation)"
    if ($null -ne $serverMain) { Write-Host "serverMain=$($serverMain.result)" }
    if ($null -ne $sourceExecution) { Write-Host "source=$($sourceExecution.result)" }
    if ($null -ne $mappedSourceExecution) { Write-Host "mappedSource=$($mappedSourceExecution.result)" }
    if ($null -ne $mappedOfflineExecution) { Write-Host "mappedOffline=$($mappedOfflineExecution.result)" }
    Write-Host "SHA-256: $sourceHash"

    $stopResult = (Invoke-Cli @('stop', [string]$process.Id)) | ConvertFrom-Json
    if (-not $stopResult.restorationVerified) {
        throw "mcREPL did not verify hook restoration: $($stopResult | ConvertTo-Json -Depth 8 -Compress)"
    }
    if ($expectedInstrumentation -and ($isVanilla -or $ExpectServerMain) -and
        ($stopResult.serverHook.state -ne 'stopped' -or -not $stopResult.serverHook.ledger.restored)) {
        throw "Server hook bytes were not verified after restoration: $($stopResult | ConvertTo-Json -Depth 8 -Compress)"
    }
    $stopResult | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath `
        (Join-Path $logs "last-$Activation-stop.json") -Encoding UTF8
    $serviceStopped = $true
    Start-Sleep -Seconds 1
    if ($process.HasExited) {
        throw "Game process exited after mcREPL stop/hook restoration with code $($process.ExitCode)."
    }
    Write-Host 'hookRestore=PASS (bridge absence verified and game remained alive)'
}
finally {
    if ($null -ne $process -and -not $process.HasExited) {
        if (-not $serviceStopped) {
            try { [void](Invoke-Cli @('stop', [string]$process.Id)) } catch { }
        }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit()
    }
    Remove-Item -LiteralPath $installedJar -Force -ErrorAction SilentlyContinue
}
