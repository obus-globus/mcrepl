param(
    [Parameter(Mandatory = $true)] [string] $Jar,
    [Parameter(Mandatory = $true)] [string] $Cache,
    [string] $Java = 'java',
    [string] $Source = (Join-Path $PSScriptRoot '..\src\testUniversal\java\fixture\UniversalSmokeRepl.java'),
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
if ($bytes.Length -lt 12 -or
    $bytes[0] -ne [byte][char]'M' -or $bytes[1] -ne [byte][char]'C' -or
    $bytes[2] -ne [byte][char]'R' -or $bytes[3] -ne [byte][char]'E' -or
    $bytes[4] -ne [byte][char]'P' -or $bytes[5] -ne [byte][char]'L' -or
    $bytes[6] -ne 3 -or $bytes[7] -ne 10) {
    throw "universal bundle does not use the compressed v3 envelope: $outputPath"
}
Write-Host "PASS: universal check/build bundle=$outputPath bytes=$($bytes.Length)"
