[CmdletBinding()]
param(
    [string] $Output,
    [switch] $Refresh
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $projectRoot 'build\reports\fabric-mapping-profiles.json'
}
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$versions = @($matrix.combinations | Where-Object loader -eq 'fabric' |
    ForEach-Object minecraftVersion)
if ($versions.Count -eq 0) { throw 'The generated target matrix contains no Fabric releases.' }

$downloads = Join-Path $projectRoot 'build\fabric-mapping-inventory'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null
$preMojmapYarn = @{
    '1.14' = '1.14+build.21'
    '1.14.1' = '1.14.1+build.10'
    '1.14.2' = '1.14.2+build.7'
    '1.14.3' = '1.14.3+build.13'
}
$profiles = foreach ($version in $versions) {
    if ($version -match '^26\.') {
        [pscustomobject][ordered]@{
            minecraftVersion = $version
            runtimeNamespace = 'official'
            intermediarySha256 = $null
            yarnVersion = $null
            yarnSha256 = $null
        }
        continue
    }
    $uri = "https://maven.fabricmc.net/net/fabricmc/intermediary/$version/intermediary-$version.jar"
    $file = Join-Path $downloads "intermediary-$version.jar"
    if ($Refresh -or -not (Test-Path -LiteralPath $file -PathType Leaf)) {
        Write-Host "Downloading $uri"
        Invoke-WebRequest -Uri $uri -OutFile $file -UseBasicParsing
    }
    $yarnVersion = $preMojmapYarn[[string]$version]
    $yarnSha256 = $null
    if (-not [string]::IsNullOrWhiteSpace($yarnVersion)) {
        $yarnUri = "https://maven.fabricmc.net/net/fabricmc/yarn/$yarnVersion/yarn-$yarnVersion-v2.jar"
        $yarnFile = Join-Path $downloads "yarn-$version-v2.jar"
        if ($Refresh -or -not (Test-Path -LiteralPath $yarnFile -PathType Leaf)) {
            Write-Host "Downloading $yarnUri"
            Invoke-WebRequest -Uri $yarnUri -OutFile $yarnFile -UseBasicParsing
        }
        $yarnSha256 = (Get-FileHash -LiteralPath $yarnFile -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    [pscustomobject][ordered]@{
        minecraftVersion = $version
        runtimeNamespace = 'intermediary'
        intermediarySha256 = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        yarnVersion = $yarnVersion
        yarnSha256 = $yarnSha256
    }
}

$document = [ordered]@{
    schema = 1
    generatedTargetCount = $versions.Count
    profiles = @($profiles)
}
$directory = Split-Path -Parent $Output
New-Item -ItemType Directory -Force -Path $directory | Out-Null
$document | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $Output -Encoding UTF8
Write-Host "FABRIC MAPPINGS: profiles=$($profiles.Count) report=$Output"
