[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Version,
    [Parameter(Mandatory = $true)] [string] $Java,
    [string] $CliJava = $env:JAVA25_HOME,
    [ValidateSet('vanilla', 'fabric', 'legacy-fabric', 'forge', 'neoforge')]
    [string] $Loader = 'vanilla',
    [ValidateSet('agent-only', 'premain-only', 'mod-only', 'mod-then-agent', 'premain-plus-mod')]
    [string] $Activation = 'agent-only',
    [string] $MappedSource,
    [string] $MappedSourceNamespace,
    [string] $MappedExpectedResult,
    [string] $McReplJar,
    [switch] $MappedVerifyOffline
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'JavaHome.ps1')
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'process-job.ps1')
$baseClient = Join-Path $projectRoot ".clients\vanilla-$Version"
$client = Join-Path $projectRoot ".clients\$Loader-$Version"
$game = Join-Path $client 'hook-run'
$jar = if ([string]::IsNullOrWhiteSpace($McReplJar)) {
    Join-Path $projectRoot 'build\libs\mcrepl.jar'
} else { [IO.Path]::GetFullPath($McReplJar) }
$snippet = Join-Path $projectRoot 'build\classes\java\testSnippet\fixture\RawClientThreadSnippet.class'
$usesPremain = $Activation -in @('premain-only', 'premain-plus-mod')
$usesMod = $Activation -in @('mod-only', 'mod-then-agent', 'premain-plus-mod')
$expectedModMode = if ($Loader -eq 'legacy-fabric') { 'fabric-mod' } else { "$Loader-mod" }
if ($Loader -eq 'vanilla' -and $usesMod) {
    throw 'Vanilla has no mod entrypoint; use agent-only or premain-only.'
}
if (Test-Path -LiteralPath (Assert-JavaHome $Java 'Java' 'JAVA25_HOME') -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (Test-Path -LiteralPath (Assert-JavaHome $CliJava 'CliJava' 'JAVA25_HOME') -PathType Container) { $CliJava = Join-Path $CliJava 'bin\java.exe' }
foreach ($required in @($Java, $CliJava, $jar, $snippet,
        (Join-Path $baseClient 'client.jar'), (Join-Path $baseClient 'version.json'),
        (Join-Path $client 'classpath.txt'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) { throw "Missing client hook fixture: $required" }
}
if ($Loader -ne 'vanilla' -and
    -not (Test-Path -LiteralPath (Join-Path $client 'profile.json') -PathType Leaf)) {
    throw "Missing loader client profile: $(Join-Path $client 'profile.json')"
}

$metadata = Get-Content -LiteralPath (Join-Path $baseClient 'version.json') -Raw | ConvertFrom-Json
$loaderProfile = if ($Loader -ne 'vanilla') {
    Get-Content -LiteralPath (Join-Path $client 'profile.json') -Raw | ConvertFrom-Json
} else { $null }
$classpath = (Get-Content -LiteralPath (Join-Path $client 'classpath.txt')) -join [IO.Path]::PathSeparator
$natives = Join-Path $baseClient 'natives'
$assetsPathFile = Join-Path $baseClient 'assets-path.txt'
$assets = if (Test-Path -LiteralPath $assetsPathFile -PathType Leaf) {
    (Get-Content -LiteralPath $assetsPathFile -Raw).Trim()
} else {
    Join-Path $baseClient 'assets'
}
if ([string]::IsNullOrWhiteSpace($assets) -or
    -not (Test-Path -LiteralPath (Join-Path $assets "indexes\$($metadata.assetIndex.id).json") -PathType Leaf)) {
    throw "Missing client asset index for Vanilla $Version under $assets"
}
$logs = Join-Path $game 'test-logs'
$mods = Join-Path $game 'mods'
$installedJar = Join-Path $mods 'mcrepl.jar'
New-Item -ItemType Directory -Force -Path $game, $logs, (Join-Path $natives 'java'),
    (Join-Path $natives 'jna'), (Join-Path $natives 'lwjgl'), (Join-Path $natives 'netty'),
    $mods | Out-Null
if ($usesMod) {
    Copy-Item -LiteralPath $jar -Destination $installedJar -Force
} else {
    Remove-Item -LiteralPath $installedJar -Force -ErrorAction SilentlyContinue
}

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

function Invoke-ClientMainProbe([Diagnostics.Process] $Process) {
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    $lastFailure = $null
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            throw "Client exited $($Process.ExitCode) before client-main execution succeeded."
        }
        try {
            return (Invoke-Cli @('exec-client', [string]$Process.Id, $snippet,
                'fixture.RawClientThreadSnippet')) | ConvertFrom-Json
        } catch {
            $lastFailure = $_
            $retryable = $_.Exception.Message -match
                'timed out after \d+ms before task \d+ started on the client main thread' -or
                $_.Exception.Message -match
                    'task \d+ started on the client main thread but did not finish' -or
                $_.Exception.Message -match 'timed out waiting for discovery file'
            if (-not $retryable) {
                throw
            }
        }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out waiting for Minecraft $Version client-main execution: $lastFailure"
}

function Wait-ForModActivation(
    [Diagnostics.Process] $Process,
    [string] $Stdout,
    [string] $Stderr) {
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    $pattern = [regex]::Escape("active mode=$expectedModMode")
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) {
            throw "Client exited $($Process.ExitCode) before $expectedModMode activation."
        }
        $text = ((Get-Content -LiteralPath $Stdout -Raw -ErrorAction SilentlyContinue) +
            (Get-Content -LiteralPath $Stderr -Raw -ErrorAction SilentlyContinue))
        if ($text -match $pattern) { return }
        Start-Sleep -Milliseconds 200
    }
    throw "Timed out waiting for $expectedModMode activation in Minecraft $Version."
}

$arguments = @(
    '-Xms384m', '-Xmx1536m',
    "-Djava.library.path=$natives",
    "-Djna.tmpdir=$(Join-Path $natives 'jna')",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$(Join-Path $natives 'lwjgl')",
    "-Dio.netty.native.workdir=$(Join-Path $natives 'netty')",
    '-Dminecraft.launcher.brand=mcrepl', '-Dminecraft.launcher.version=0.2.0'
)
function Expand-LaunchValue([string] $Value) {
    $replacements = [ordered]@{
        '${auth_player_name}' = 'mcREPL'
        '${version_name}' = $Version
        '${game_directory}' = $game
        '${assets_root}' = $assets
        '${assets_index_name}' = [string]$metadata.assetIndex.id
        '${auth_uuid}' = '00000000000000000000000000000001'
        '${auth_access_token}' = '0'
        '${user_properties}' = '{}'
        '${user_type}' = 'legacy'
        '${clientid}' = '0'
        '${auth_xuid}' = '0'
        '${version_type}' = 'release'
        '${natives_directory}' = $natives
        '${library_directory}' = (Join-Path $client 'libraries')
        '${classpath_separator}' = [IO.Path]::PathSeparator
        '${classpath}' = $classpath
        '${launcher_name}' = 'mcrepl'
        '${launcher_version}' = '0.2.0'
    }
    foreach ($entry in $replacements.GetEnumerator()) {
        $Value = $Value.Replace([string]$entry.Key, [string]$entry.Value)
    }
    return $Value
}
if ($null -ne $metadata.logging -and $null -ne $metadata.logging.client) {
    $arguments += "-Dlog4j.configurationFile=$(Join-Path $baseClient $metadata.logging.client.file.id)"
}
$mainClass = if ($Loader -ne 'vanilla') { [string]$loaderProfile.mainClass }
    else { [string]$metadata.mainClass }
if ($Loader -in @('fabric', 'legacy-fabric')) { $arguments += "-Dfabric.gameVersion=$Version" }
if ($Loader -in @('forge', 'neoforge')) {
    # Forge 49+ resolves its Minecraft/module artifacts through this launcher-owned property.
    # Supplying it for all Forge-family clients is harmless on older generations and keeps the
    # normalized profile independent of whichever official launcher installed it.
    $arguments += "-DlibraryDirectory=$(Join-Path $client 'libraries')"
}
foreach ($value in @($loaderProfile.jvmArguments)) {
    $arguments += Expand-LaunchValue ([string]$value)
}
if ($usesPremain) {
    $agentJar = if ($usesMod) { $installedJar } else { $jar }
    $arguments += "-javaagent:$agentJar=port=0"
}
$commonGameArguments = @(
    '-cp', $classpath, $mainClass,
    '--username', 'mcREPL', '--version', $Version, '--gameDir', $game,
    '--assetsDir', $assets, '--assetIndex', [string]$metadata.assetIndex.id,
    '--uuid', '00000000000000000000000000000001', '--accessToken', '0',
    '--userProperties', '{}',
    '--clientId', '0', '--xuid', '0', '--versionType', 'release',
    '--width', '854', '--height', '480'
)
$loaderGameArguments = @($loaderProfile.gameArguments | ForEach-Object {
    Expand-LaunchValue ([string]$_)
})
if ($null -ne $loaderProfile -and [bool]$loaderProfile.gameArgumentsComplete) {
    $arguments += @('-cp', $classpath, $mainClass) + $loaderGameArguments
} else {
    $arguments += $commonGameArguments + $loaderGameArguments
}

$process = $null
$serviceStopped = $false
$attachDurationMs = $null
$attachTiming = $null
$executionDurationMs = $null
try {
    $stdout = Join-Path $logs "client.$Activation.out.log"
    $stderr = Join-Path $logs "client.$Activation.err.log"
    Remove-Item -LiteralPath $stdout, $stderr, (Join-Path $game 'logs\latest.log') -Force -ErrorAction SilentlyContinue
    $process = Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $game `
        -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    Register-McReplFixtureProcess $process
    Wait-ForClient $process $stdout $stderr
    if ($usesMod) { Wait-ForModActivation $process $stdout $stderr }
    if ($Activation -in @('agent-only', 'mod-then-agent')) {
        $attachWatch = [Diagnostics.Stopwatch]::StartNew()
        try {
            $attachOutput = Invoke-Cli @('attach', [string]$process.Id)
            $attachTiming = @($attachOutput -split "`n" | Where-Object { $_ -like 'attach timing *' }) |
                Select-Object -Last 1
        } finally {
            $attachWatch.Stop()
            $attachDurationMs = [Math]::Round($attachWatch.Elapsed.TotalMilliseconds, 1)
        }
    }
    $executionWatch = [Diagnostics.Stopwatch]::StartNew()
    try {
        $execution = Invoke-ClientMainProbe $process
    } finally {
        $executionWatch.Stop()
        $executionDurationMs = [Math]::Round($executionWatch.Elapsed.TotalMilliseconds, 1)
    }
    if (-not $execution.ok -or $execution.executionMode -ne 'client-main' -or
        $execution.result -notmatch '^client-main;current=(Client thread|Render thread|main);mode=client-main$') {
        throw "Client-main execution failed: $($execution | ConvertTo-Json -Depth 6 -Compress)"
    }
    $mappedExecution = $null
    $mappedOfflineExecution = $null
    if (-not [string]::IsNullOrWhiteSpace($MappedSource)) {
        if ([string]::IsNullOrWhiteSpace($MappedSourceNamespace)) {
            throw 'MappedSourceNamespace is required with MappedSource.'
        }
        $mappedArguments = @('run', [string]$process.Id, $MappedSource,
            "--source-namespace=$MappedSourceNamespace", "--minecraft=$Version",
            '--mode=client-main', '--verbose')
        $mappedOutput = Invoke-Cli $mappedArguments
        $mappedExecution = (($mappedOutput -split "`n") | Select-Object -Last 1) |
            ConvertFrom-Json
        if (-not $mappedExecution.ok -or
            ($MappedExpectedResult -and $mappedExecution.result -ne $MappedExpectedResult)) {
            throw "Mapped client source execution failed: $mappedOutput"
        }
        if ($MappedVerifyOffline) {
            $offlineOutput = Invoke-Cli ($mappedArguments + '--offline')
            $mappedOfflineExecution = (($offlineOutput -split "`n") | Select-Object -Last 1) |
                ConvertFrom-Json
            if (-not $mappedOfflineExecution.ok -or
                $mappedOfflineExecution.result -ne $mappedExecution.result) {
                throw "Offline mapped client source execution failed: $offlineOutput"
            }
        }
    }
    $info = (Invoke-Cli @('info', [string]$process.Id)) | ConvertFrom-Json
    $requiredAgentMode = if ($Activation -eq 'mod-only') { $null }
        elseif ($usesPremain) { 'premain' } else { 'agentmain' }
    $expectedInstrumentation = $Activation -ne 'mod-only'
    $expectedPlan = if ($info.target.runtimeNamespace -eq 'intermediary') {
        if ($Loader -eq 'legacy-fabric') {
            'client-legacy-fabric-intermediary-*'
        } else {
            'client-fabric-intermediary-*'
        }
    } elseif ($info.target.runtimeNamespace -eq 'mojmap') {
        'client-mojmap-*'
    } elseif ($info.target.runtimeNamespace -like 'forge-official-srg:*') {
        'client-forge-official-srg-*'
    } elseif ($info.target.runtimeNamespace -like 'forge-srg:*') {
        'client-forge-srg-*'
    } else {
        'client-vanilla-obfuscated-*'
    }
    $expectedTopLoader = if ($Loader -eq 'vanilla') { 'none' }
        elseif ($Loader -eq 'legacy-fabric') { 'fabric' } else { $Loader }
    if (-not $info.minecraft -or $info.side -ne 'client' -or
        $info.loader -ne $expectedTopLoader -or
        ([bool]$info.instrumentation -ne $expectedInstrumentation) -or
        ($null -ne $requiredAgentMode -and
            @($info.activationModes) -notcontains $requiredAgentMode) -or
        ($usesMod -and @($info.activationModes) -notcontains $expectedModMode) -or
        $info.target.loader -ne $Loader -or
        $info.target.minecraftVersion -ne $Version -or
        -not $info.mainThread.clientMainAvailable -or
        ($expectedInstrumentation -and (
            $info.mainThread.clientHook.state -ne 'installed' -or
            $info.mainThread.clientHook.plan -notlike $expectedPlan))) {
        throw "Unexpected client hook state: $($info | ConvertTo-Json -Depth 8 -Compress)"
    }

    $stop = (Invoke-Cli @('stop', [string]$process.Id)) | ConvertFrom-Json
    if (-not $stop.restorationVerified -or
        ($expectedInstrumentation -and ($stop.clientHook.state -ne 'stopped' -or
            -not $stop.clientHook.ledger.restored))) {
        throw "Client hook restoration failed: $($stop | ConvertTo-Json -Depth 8 -Compress)"
    }
    $serviceStopped = $true
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw "Client exited after hook restoration with code $($process.ExitCode)." }
    [ordered]@{
        loader = $Loader
        version = $Version
        activation = $Activation
        pid = $process.Id
        attachDurationMs = $attachDurationMs
        attachTiming = $attachTiming
        executionDurationMs = $executionDurationMs
        plan = $info.mainThread.clientHook.plan
        execution = $execution
        mappedExecution = $mappedExecution
        mappedOfflineExecution = $mappedOfflineExecution
        restoration = $stop
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath `
        (Join-Path $logs "last-$Activation.json") -Encoding UTF8
    Write-Host "PASS: $Loader-client-$Version activation=$Activation attachMs=$attachDurationMs plan=$($info.mainThread.clientHook.plan)"
    if ($attachTiming) { Write-Host $attachTiming }
    Write-Host "clientMainMs=$executionDurationMs clientMain=$($execution.result) hookRestore=PASS"
}
finally {
    if ($null -ne $process -and -not $process.HasExited) {
        if (-not $serviceStopped) { try { [void](Invoke-Cli @('stop', [string]$process.Id)) } catch {} }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $process.WaitForExit()
    }
    foreach ($stream in @('out', 'err')) {
        $specific = Join-Path $logs "client.$Activation.$stream.log"
        $latest = Join-Path $logs "client.$stream.log"
        if (Test-Path -LiteralPath $specific -PathType Leaf) {
            Copy-Item -LiteralPath $specific -Destination $latest -Force -ErrorAction SilentlyContinue
        }
    }
}
