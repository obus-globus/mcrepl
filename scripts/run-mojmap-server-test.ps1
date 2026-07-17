[CmdletBinding()]
param(
    [string] $Java8 = $env:JAVA8_HOME,
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [string] $CliJava = $env:JAVA25_HOME,
    [ValidateSet('vanilla-1.14.4', 'vanilla-1.16.5', 'vanilla-1.17.1', 'vanilla-1.20.1',
        'vanilla-1.21.4', 'vanilla-26.2')]
    [string[]] $Profile = @('vanilla-1.14.4', 'vanilla-1.16.5', 'vanilla-1.17.1', 'vanilla-1.20.1',
        'vanilla-1.21.4', 'vanilla-26.2')
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapServerSnippet.java'
$cases = @(@(
    [pscustomobject]@{ Profile = 'vanilla-1.14.4'; Version = '1.14.4'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.16.5'; Version = '1.16.5'; Java = $Java8 },
    [pscustomobject]@{ Profile = 'vanilla-1.17.1'; Version = '1.17.1'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.20.1'; Version = '1.20.1'; Java = $Java17 },
    [pscustomobject]@{ Profile = 'vanilla-1.21.4'; Version = '1.21.4'; Java = $Java21 },
    [pscustomobject]@{ Profile = 'vanilla-26.2'; Version = '26.2'; Java = $Java25 }
) | Where-Object { $Profile -contains $_.Profile })

foreach ($case in $cases) {
    & $runner -Profile $case.Profile -Activation agent-only -Java $case.Java -CliJava $CliJava `
        -ExpectServerMain -MappedSource $source -MappedSourceNamespace mojmap `
        -MappedMinecraftVersion $case.Version `
        -MappedExpectedResult 'mojmap=current-version-present;mode=server-main' -MappedVerifyOffline
    if ($LASTEXITCODE -ne 0) { throw "Mojmap server test exited $LASTEXITCODE for $($case.Profile)" }
}
