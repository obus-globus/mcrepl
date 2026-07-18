[CmdletBinding()]
param(
    [string] $Output,
    [switch] $Refresh
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $projectRoot 'build\reports\neoforge-mapping-profiles.json'
}
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$downloads = Join-Path $projectRoot 'build\neoforge-mapping-inventory'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null

function Get-Artifact([string] $Uri, [string] $File) {
    if ($Refresh -or -not (Test-Path -LiteralPath $File -PathType Leaf)) {
        Write-Host "Downloading $Uri"
        Invoke-WebRequest -Uri $Uri -OutFile $File -UseBasicParsing
    }
}

function Read-ZipText([string] $File, [string] $EntryName) {
    $archive = [IO.Compression.ZipFile]::OpenRead($File)
    try {
        $entry = $archive.GetEntry($EntryName)
        if ($null -eq $entry) { throw "$File does not contain $EntryName" }
        $reader = [IO.StreamReader]::new($entry.Open())
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $archive.Dispose() }
}

$profiles = foreach ($target in $matrix.combinations | Where-Object loader -eq 'neoforge') {
    $version = [string]$target.minecraftVersion
    $loaderVersion = [string]$target.loaderVersion
    if ($version -ne '1.20.1') {
        [pscustomobject][ordered]@{
            minecraftVersion = $version
            loaderVersion = $loaderVersion
            mappingFormat = 'identity'
            loaderArtifactSha1 = $null
            mcpConfigCoordinate = $null
            mcpConfigSha1 = $null
        }
        continue
    }

    $userdev = Join-Path $downloads "forge-$loaderVersion-userdev.jar"
    $userdevUri = "https://maven.neoforged.net/releases/net/neoforged/forge/$loaderVersion/forge-$loaderVersion-userdev.jar"
    Get-Artifact $userdevUri $userdev
    $config = (Read-ZipText $userdev 'config.json') | ConvertFrom-Json
    $mcpCoordinate = [string]$config.mcp
    if ($mcpCoordinate -notmatch '^de\.oceanlabs\.mcp:mcp_config:([^@]+)@zip$') {
        throw "NeoForge $version declares unsupported MCPConfig coordinate: $mcpCoordinate"
    }
    $mcpVersion = $Matches[1]
    $mcpFile = Join-Path $downloads "mcp_config-$mcpVersion.zip"
    $mcpUri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/mcp_config/$mcpVersion/mcp_config-$mcpVersion.zip"
    Get-Artifact $mcpUri $mcpFile
    $header = ((Read-ZipText $mcpFile 'config/joined.tsrg') -split "`r?`n", 2)[0]
    if (-not $header.StartsWith('tsrg2 ')) { throw "NeoForge $version MCPConfig is not TSRG2" }
    [pscustomobject][ordered]@{
        minecraftVersion = $version
        loaderVersion = $loaderVersion
        mappingFormat = 'tsrg-v2-official'
        loaderArtifactSha1 = (Get-FileHash -LiteralPath $userdev -Algorithm SHA1).Hash.ToLowerInvariant()
        mcpConfigCoordinate = $mcpCoordinate
        mcpConfigSha1 = (Get-FileHash -LiteralPath $mcpFile -Algorithm SHA1).Hash.ToLowerInvariant()
    }
}

$directory = Split-Path -Parent $Output
New-Item -ItemType Directory -Force -Path $directory | Out-Null
[ordered]@{
    schema = 1
    generatedNeoForgeTargetCount = @(
        $matrix.combinations | Where-Object loader -eq 'neoforge').Count
    profiles = @($profiles)
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $Output -Encoding UTF8
Write-Host "NEOFORGE MAPPINGS: profiles=$($profiles.Count) report=$Output"
