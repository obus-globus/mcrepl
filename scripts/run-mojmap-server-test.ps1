[CmdletBinding()]
param(
    [string] $Java17 = $env:JAVA17_HOME,
    [string] $CliJava = $env:JAVA25_HOME
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runner = Join-Path $PSScriptRoot 'run-loader-server-test.ps1'
$source = Join-Path $projectRoot 'src\testMappedSource\java\spike\MojmapServerSnippet.java'

& $runner -Profile vanilla-1.20.1 -Activation agent-only -Java $Java17 -CliJava $CliJava `
    -ExpectServerMain -MappedSource $source -MappedSourceNamespace mojmap `
    -MappedMinecraftVersion 1.20.1 -MappedExpectedResult 'mojmap=1.20.1;mode=server-main' `
    -MappedVerifyOffline
if ($LASTEXITCODE -ne 0) { throw "Mojmap server test exited $LASTEXITCODE" }
