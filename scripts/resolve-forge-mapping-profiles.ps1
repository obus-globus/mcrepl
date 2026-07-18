[CmdletBinding()]
param(
    [string] $Output,
    [switch] $Refresh
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $projectRoot 'build\reports\forge-mapping-profiles.json'
}
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$downloads = Join-Path $projectRoot 'build\forge-mapping-inventory'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null
$mcpMetadata = @{}

function Read-ZipText([string] $File, [string] $EntryName) {
    $archive = [IO.Compression.ZipFile]::OpenRead($File)
    try {
        $entry = $archive.GetEntry($EntryName)
        if ($null -eq $entry) { throw "$File does not contain $EntryName" }
        $reader = [IO.StreamReader]::new($entry.Open())
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $archive.Dispose() }
}

function Get-Artifact([string] $Uri, [string] $File) {
    if ($Refresh -or -not (Test-Path -LiteralPath $File -PathType Leaf)) {
        Write-Host "Downloading $Uri"
        Invoke-WebRequest -Uri $Uri -OutFile $File -UseBasicParsing
    }
}

function Get-McpVersions([string] $Artifact) {
    if (-not $script:mcpMetadata.ContainsKey($Artifact)) {
        $metadataFile = Join-Path $downloads "$Artifact-maven-metadata.xml"
        Get-Artifact "https://maven.minecraftforge.net/de/oceanlabs/mcp/$Artifact/maven-metadata.xml" `
            $metadataFile
        [xml]$metadata = Get-Content -LiteralPath $metadataFile -Raw
        $script:mcpMetadata[$Artifact] = @($metadata.metadata.versioning.versions.version)
    }
    return @($script:mcpMetadata[$Artifact])
}

function Resolve-McpNames([string] $MinecraftVersion) {
    $stableVersions = @(Get-McpVersions 'mcp_stable')
    $stableSuffixes = @("-$MinecraftVersion")
    if ($MinecraftVersion -match '^(1\.\d+)\.') { $stableSuffixes += "-$($Matches[1])" }
    foreach ($suffix in $stableSuffixes) {
        $matches = @($stableVersions | Where-Object { $_.EndsWith($suffix) } | Sort-Object {
            [int](($_ -split '-', 2)[0])
        } -Descending)
        if ($matches.Count -ne 0) {
            return [pscustomobject]@{ Artifact = 'mcp_stable'; Version = [string]$matches[0] }
        }
    }
    $snapshots = @(Get-McpVersions 'mcp_snapshot' | Where-Object {
        $_.EndsWith("-$MinecraftVersion")
    } | Sort-Object -Descending)
    if ($snapshots.Count -eq 0) {
        throw "No exact MCP stable or snapshot names exist for Minecraft $MinecraftVersion"
    }
    return [pscustomobject]@{ Artifact = 'mcp_snapshot'; Version = [string]$snapshots[0] }
}

function Resolve-McpNamesArtifact([string] $MinecraftVersion) {
    $names = Resolve-McpNames $MinecraftVersion
    $file = Join-Path $downloads "$($names.Artifact)-$($names.Version).zip"
    $uri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/$($names.Artifact)/$($names.Version)/$($names.Artifact)-$($names.Version).zip"
    Get-Artifact $uri $file
    return [pscustomobject]@{
        mappingVersion = if ($names.Artifact -eq 'mcp_stable') {
            'stable-' + (($names.Version -split '-', 2)[0])
        } else {
            'snapshot-' + (($names.Version -split '-', 2)[0])
        }
        namesArtifact = [string]$names.Artifact
        namesCoordinate = "de.oceanlabs.mcp:$($names.Artifact):$($names.Version)"
        namesSha1 = (Get-FileHash -LiteralPath $file -Algorithm SHA1).Hash.ToLowerInvariant()
    }
}

$profiles = foreach ($target in $matrix.combinations | Where-Object loader -eq 'forge') {
    $version = [string]$target.minecraftVersion
    $parts = $version.Split('.')
    $minor = if ($parts[0] -eq '1') { [int]$parts[1] } else { 0 }
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    $namedProductionRuntime = $version -match '^26\.' -or
        ($parts[0] -eq '1' -and ($minor -gt 20 -or ($minor -eq 20 -and $patch -ge 6)))
    if ($namedProductionRuntime) {
        [pscustomobject][ordered]@{
            minecraftVersion = $version
            loaderVersion = [string]$target.loaderVersion
            forgeCoordinate = [string]$target.artifactVersion
            forgeClassifier = 'userdev'
            mappingFormat = 'identity'
            mappingVersion = 'identity'
            forgeSha1 = $null
            mcpConfigCoordinate = $null
            mcpConfigSha1 = $null
        }
        continue
    }
    if ($parts[0] -ne '1') { continue }

    if ($version -eq '1.7.10') {
        [pscustomobject][ordered]@{
            minecraftVersion = $version
            loaderVersion = [string]$target.loaderVersion
            forgeCoordinate = [string]$target.artifactVersion
            forgeClassifier = 'userdev'
            mappingFormat = 'classic-srg'
            forgeSha1 = '5670a6438e76598e1d6e4e190982d80a0d626a7c'
            mappingVersion = 'stable-12'
            namesArtifact = $null
            namesCoordinate = $null
            namesSha1 = $null
            mcpConfigCoordinate = $null
            mcpConfigSha1 = $null
        }
        continue
    }

    if ($minor -le 12 -and $version -ne '1.12.2') {
        $coordinate = [string]$target.artifactVersion
        $forgeFile = Join-Path $downloads "forge-$coordinate-universal.jar"
        $forgeUri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$coordinate/forge-$coordinate-universal.jar"
        Get-Artifact $forgeUri $forgeFile
        $names = Resolve-McpNamesArtifact $version
        [pscustomobject][ordered]@{
            minecraftVersion = $version
            loaderVersion = [string]$target.loaderVersion
            forgeCoordinate = $coordinate
            forgeClassifier = 'universal'
            mappingFormat = 'lzma-srg'
            forgeSha1 = (Get-FileHash -LiteralPath $forgeFile -Algorithm SHA1).Hash.ToLowerInvariant()
            mappingVersion = $names.mappingVersion
            namesArtifact = $names.namesArtifact
            namesCoordinate = $names.namesCoordinate
            namesSha1 = $names.namesSha1
            mcpConfigCoordinate = $null
            mcpConfigSha1 = $null
        }
        continue
    }

    $coordinate = [string]$target.artifactVersion
    $safe = $coordinate.Replace(':', '_')
    $classifier = if ($minor -eq 12) { 'userdev3' } else { 'userdev' }
    $userdevFile = Join-Path $downloads "forge-$safe-$classifier.jar"
    $userdevUri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$coordinate/forge-$coordinate-$classifier.jar"
    Get-Artifact $userdevUri $userdevFile
    $config = (Read-ZipText $userdevFile 'config.json') | ConvertFrom-Json
    $mcpCoordinate = [string]$config.mcp
    if ($mcpCoordinate -notmatch '^de\.oceanlabs\.mcp:mcp_config:([^@]+)@zip$') {
        throw "Forge $version declares unsupported MCPConfig coordinate: $mcpCoordinate"
    }
    $mcpVersion = $Matches[1]
    $mcpFile = Join-Path $downloads "mcp_config-$mcpVersion.zip"
    $mcpUri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/mcp_config/$mcpVersion/mcp_config-$mcpVersion.zip"
    Get-Artifact $mcpUri $mcpFile
    $header = ((Read-ZipText $mcpFile 'config/joined.tsrg') -split "`r?`n", 2)[0]
    $officialNames = $minor -gt 14 -or ($minor -eq 14 -and $patch -ge 4)
    $names = if ($officialNames) { $null } else { Resolve-McpNamesArtifact $version }
    [pscustomobject][ordered]@{
        minecraftVersion = $version
        loaderVersion = [string]$target.loaderVersion
        forgeCoordinate = $coordinate
        forgeClassifier = $classifier
        mappingFormat = if ($header.StartsWith('tsrg2 ')) { 'tsrg-v2-official' } else { 'tsrg-v1' }
        forgeSha1 = (Get-FileHash -LiteralPath $userdevFile -Algorithm SHA1).Hash.ToLowerInvariant()
        mappingVersion = if ($officialNames) { 'official' } else { $names.mappingVersion }
        namesArtifact = if ($officialNames) { $null } else { $names.namesArtifact }
        namesCoordinate = if ($officialNames) { $null } else { $names.namesCoordinate }
        namesSha1 = if ($officialNames) { $null } else { $names.namesSha1 }
        mcpConfigCoordinate = $mcpCoordinate
        mcpConfigSha1 = (Get-FileHash -LiteralPath $mcpFile -Algorithm SHA1).Hash.ToLowerInvariant()
    }
}

$document = [ordered]@{
    schema = 1
    generatedForgeTargetCount = @($matrix.combinations | Where-Object loader -eq 'forge').Count
    generatedProfiles = @($profiles).Count
    profiles = @($profiles)
}
$directory = Split-Path -Parent $Output
New-Item -ItemType Directory -Force -Path $directory | Out-Null
$document | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $Output -Encoding UTF8
Write-Host "FORGE MAPPINGS: profiles=$($profiles.Count) report=$Output"
