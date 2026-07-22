param(
    [Parameter(Mandatory = $true)] [string] $Jar,
    [Parameter(Mandatory = $true)] [string] $Cache,
    [string] $Java = 'java',
    [string] $Source = (Join-Path $PSScriptRoot '..\src\testUniversal\java\spike\UniversalSmokeRepl.java'),
    [string] $Output,
    [switch] $Online
)

$ErrorActionPreference = 'Stop'
$jarPath = (Resolve-Path -LiteralPath $Jar).Path
$sourcePath = (Resolve-Path -LiteralPath $Source).Path
$cachePath = (Resolve-Path -LiteralPath $Cache).Path
$sourceBase = [System.IO.Path]::GetFileNameWithoutExtension($sourcePath)
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $PSScriptRoot "..\build\reports\$sourceBase.mcrepl"
}
$outputPath = [System.IO.Path]::GetFullPath($Output)
[System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($outputPath)) | Out-Null

[string[]] $networkMode = if ($Online) { @() } else { @('--offline') }
& $Java -jar $jarPath check $sourcePath "--cache=$cachePath" @networkMode
if ($LASTEXITCODE -ne 0) { throw "universal check failed ($LASTEXITCODE)" }

& $Java -jar $jarPath build $sourcePath "--out=$outputPath" "--cache=$cachePath" @networkMode
if ($LASTEXITCODE -ne 0) { throw "universal build failed ($LASTEXITCODE)" }

if (-not (Test-Path -LiteralPath $outputPath -PathType Leaf)) {
    throw "universal bundle was not written: $outputPath"
}
$bytes = [System.IO.File]::ReadAllBytes($outputPath)
if ($bytes.Length -lt 4 -or $bytes[0] -ne 0x50 -or $bytes[1] -ne 0x4b) {
    throw "universal bundle is not a ZIP: $outputPath"
}
Write-Host "PASS: universal check/build bundle=$outputPath bytes=$($bytes.Length)"
