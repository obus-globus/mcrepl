[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Java8,
    [string] $Java25,
    [ValidateSet('jre8-to-jre8', 'jre8-to-java25', 'jdk25-to-jre8', 'jdk25-to-jdk25')]
    [string[]] $Case = @('jre8-to-jre8', 'jre8-to-java25', 'jdk25-to-jre8', 'jdk25-to-jdk25'),
    [switch] $SkipBuild
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$isWindowsHost = [System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT
$gradle = Join-Path $projectRoot $(if ($isWindowsHost) { 'gradlew.bat' } else { 'gradlew' })
$results = Join-Path $projectRoot 'build/test-results'

function Resolve-Java([string] $Location, [bool] $PreferJre) {
    if (Test-Path -LiteralPath $Location -PathType Leaf) {
        return (Get-Item -LiteralPath $Location).FullName
    }
    $names = if ($script:isWindowsHost) { @('java.exe', 'java') } else { @('java', 'java.exe') }
    $parents = if ($PreferJre) { @('jre/bin', 'bin') } else { @('bin', 'jre/bin') }
    foreach ($parent in $parents) {
        foreach ($name in $names) {
            $candidate = Join-Path $Location (Join-Path $parent $name)
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                return (Get-Item -LiteralPath $candidate).FullName
            }
        }
    }
    throw "Could not find java under $Location"
}

function Wait-ForTarget([System.Diagnostics.Process] $Process, [string] $Log) {
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($Process.HasExited) { throw "Target exited before readiness. Log: $Log" }
        if ((Test-Path -LiteralPath $Log) -and
            ((Get-Content -LiteralPath $Log -Raw -ErrorAction SilentlyContinue) -match 'TARGET_READY')) { return }
        Start-Sleep -Milliseconds 100
    }
    throw "Timed out waiting for target readiness. Log: $Log"
}

function Invoke-Cli([string] $Java, [string[]] $Arguments) {
    $output = & $Java -jar $script:jar @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mcREPL CLI failed ($LASTEXITCODE): $($Arguments -join ' ')`n$($output -join "`n")"
    }
    return ($output -join "`n")
}

function Invoke-AttachCase(
    [string] $Name,
    [string] $InjectorJava,
    [string] $TargetJava,
    [string] $ExpectedMechanismText) {
    $target = $null
    try {
        Write-Host "Testing $Name..."
        $out = Join-Path $results "$Name.out.log"
        $err = Join-Path $results "$Name.err.log"
        Remove-Item -LiteralPath $out, $err -Force -ErrorAction SilentlyContinue
        $arguments = @('-cp', $script:targetClasses,
            'dev.mcrepl.universal.fixture.SleepTarget', '120000')
        $start = @{
            FilePath = $TargetJava
            ArgumentList = $arguments
            PassThru = $true
            RedirectStandardOutput = $out
            RedirectStandardError = $err
        }
        if ($script:isWindowsHost) { $start.WindowStyle = 'Hidden' }
        $target = Start-Process @start
        Wait-ForTarget $target $out

        $attach = Invoke-Cli $InjectorJava @('attach', [string]$target.Id)
        if ($attach -notlike "*$ExpectedMechanismText*") {
            throw "Attach did not report '$ExpectedMechanismText':`n$attach"
        }
        $info = (Invoke-Cli $InjectorJava @('info', [string]$target.Id)) | ConvertFrom-Json
        if (-not $info.instrumentation -or @($info.activationModes) -notcontains 'agentmain') {
            throw "Target did not activate through agentmain: $($info | ConvertTo-Json -Compress)"
        }
        $exec = (Invoke-Cli $InjectorJava @(
            'exec', [string]$target.Id, $script:snippetClass, 'fixture.HelloSnippet')) | ConvertFrom-Json
        if (-not $exec.ok -or $exec.result -notlike 'hello-from-submitted-bytecode*') {
            throw "Unexpected execution result: $($exec | ConvertTo-Json -Compress)"
        }
        Write-Host "PASS: $Name"
    }
    finally {
        if ($null -ne $target -and -not $target.HasExited) {
            try { [void](Invoke-Cli $InjectorJava @('stop', [string]$target.Id)) } catch {}
            Stop-Process -Id $target.Id -Force -ErrorAction SilentlyContinue
            $target.WaitForExit()
        }
    }
}

if (-not $SkipBuild) {
    & $gradle --no-daemon -p $projectRoot prepareMcRepl
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
}

$script:jar = Join-Path $projectRoot 'build/libs/mcrepl.jar'
$script:targetClasses = Join-Path $projectRoot 'build/classes/java/testTarget'
$script:snippetClass = Join-Path $projectRoot 'build/classes/java/testSnippet/fixture/HelloSnippet.class'
$java8Jre = Resolve-Java $Java8 $true
New-Item -ItemType Directory -Force -Path $results | Out-Null

if ('jre8-to-jre8' -in $Case) {
    Invoke-AttachCase 'jre8-to-jre8' $java8Jre $java8Jre 'native jattach (jdk.attach unavailable or failed)'
}

if ($Java25) {
    $java25Executable = Resolve-Java $Java25 $false
    if ('jre8-to-java25' -in $Case) {
        Invoke-AttachCase 'jre8-to-java25' $java8Jre $java25Executable 'native jattach (jdk.attach unavailable or failed)'
    }
    if ('jdk25-to-jre8' -in $Case) {
        Invoke-AttachCase 'jdk25-to-jre8' $java25Executable $java8Jre 'JDK Attach API'
    }
    if ('jdk25-to-jdk25' -in $Case) {
        Invoke-AttachCase 'jdk25-to-jdk25' $java25Executable $java25Executable 'JDK Attach API'
    }
}

Write-Host 'PASS: JRE/native attach matrix'
