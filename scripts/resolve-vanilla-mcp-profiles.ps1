[CmdletBinding()]
param(
    [string] $Output,
    [switch] $Refresh
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $projectRoot 'build\reports\vanilla-mcp-profiles.json'
}
$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$downloads = Join-Path $projectRoot 'build\vanilla-mcp-inventory'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null
$metadata = @{}
$missing = [Collections.Generic.List[object]]::new()

function Get-Artifact([string] $Uri, [string] $File) {
    if ($Refresh -or -not (Test-Path -LiteralPath $File -PathType Leaf)) {
        Write-Host "Downloading $Uri"
        Invoke-WebRequest -Uri $Uri -OutFile $File -UseBasicParsing
    }
}

function Assert-ZipEntry([string] $File, [string] $EntryName) {
    $archive = [IO.Compression.ZipFile]::OpenRead($File)
    try {
        if ($null -eq $archive.GetEntry($EntryName)) { throw "$File does not contain $EntryName" }
    } finally { $archive.Dispose() }
}

function Get-McpVersions([string] $Artifact) {
    if (-not $script:metadata.ContainsKey($Artifact)) {
        $file = Join-Path $downloads "$Artifact-maven-metadata.xml"
        Get-Artifact "https://maven.minecraftforge.net/de/oceanlabs/mcp/$Artifact/maven-metadata.xml" $file
        [xml]$xml = Get-Content -LiteralPath $file -Raw
        $script:metadata[$Artifact] = @($xml.metadata.versioning.versions.version)
    }
    return @($script:metadata[$Artifact])
}

function Resolve-McpNames([string] $MinecraftVersion) {
    $stable = @(Get-McpVersions 'mcp_stable')
    $exactStable = @($stable | Where-Object { $_.EndsWith("-$MinecraftVersion") } |
        Sort-Object { [int](($_ -split '-', 2)[0]) } -Descending)
    if ($exactStable.Count -ne 0) {
        return [pscustomobject]@{ Artifact = 'mcp_stable'; Version = [string]$exactStable[0] }
    }
    $snapshot = @(Get-McpVersions 'mcp_snapshot' | Where-Object {
        $_.EndsWith("-$MinecraftVersion")
    } | Sort-Object -Descending)
    if ($snapshot.Count -ne 0) {
        return [pscustomobject]@{ Artifact = 'mcp_snapshot'; Version = [string]$snapshot[0] }
    }
    if ($MinecraftVersion -match '^(1\.\d+)\.') {
        $base = $Matches[1]
        $baseStable = @($stable | Where-Object { $_.EndsWith("-$base") } |
            Sort-Object { [int](($_ -split '-', 2)[0]) } -Descending)
        if ($baseStable.Count -ne 0) {
            return [pscustomobject]@{ Artifact = 'mcp_stable'; Version = [string]$baseStable[0] }
        }
    }
    throw "No MCP names exist for Minecraft $MinecraftVersion"
}

$forgeVersions = @($matrix.combinations | Where-Object loader -eq 'forge' |
    ForEach-Object minecraftVersion)
$targets = @($matrix.combinations | Where-Object {
    if ($_.loader -ne 'vanilla') { return $false }
    $version = [string]$_.minecraftVersion
    if ($version -notmatch '^1\.(\d+)(?:\.(\d+))?$') { return $false }
    $minor = [int]$Matches[1]
    $patch = if ($Matches[2]) { [int]$Matches[2] } else { 0 }
    return ($minor -lt 14 -or ($minor -eq 14 -and $patch -lt 4)) -and
        $forgeVersions -notcontains $version
})

$profiles = foreach ($target in $targets) {
    $version = [string]$target.minecraftVersion
    $minor = [int]($version.Split('.')[1])
    if ($minor -ge 13) {
        $configs = @(Get-McpVersions 'mcp_config' | Where-Object {
            $_.StartsWith("$version-")
        } | Sort-Object -Descending)
        if ($configs.Count -eq 0) { throw "No exact MCPConfig exists for Minecraft $version" }
        $configVersion = [string]$configs[0]
        $srgArtifact = 'mcp_config'
        $srgFile = Join-Path $downloads "mcp_config-$configVersion.zip"
        $srgUri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/mcp_config/$configVersion/mcp_config-$configVersion.zip"
        $srgCoordinate = "de.oceanlabs.mcp:mcp_config:$configVersion@zip"
        $srgEntry = 'config/joined.tsrg'
        $mappingFormat = 'tsrg-v1'
    } else {
        $srgArtifact = 'mcp'
        $srgFile = Join-Path $downloads "mcp-$version-srg.zip"
        $srgUri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/mcp/$version/mcp-$version-srg.zip"
        $srgCoordinate = "de.oceanlabs.mcp:mcp:${version}:srg"
        $srgEntry = 'joined.srg'
        $mappingFormat = 'classic-srg'
    }
    try {
        Get-Artifact $srgUri $srgFile
    } catch {
        $missing.Add([pscustomobject][ordered]@{
            minecraftVersion = $version
            missingArtifact = $srgCoordinate
            reason = $_.Exception.Message
        })
        Write-Warning "No direct MCP SRG artifact for Vanilla $version"
        continue
    }
    Assert-ZipEntry $srgFile $srgEntry
    try {
        $names = Resolve-McpNames $version
    } catch {
        $missing.Add([pscustomobject][ordered]@{
            minecraftVersion = $version
            missingArtifact = 'MCP friendly names'
            reason = $_.Exception.Message
        })
        Write-Warning "No direct MCP friendly names for Vanilla $version"
        continue
    }
    $namesFile = Join-Path $downloads "$($names.Artifact)-$($names.Version).zip"
    $namesUri = "https://maven.minecraftforge.net/de/oceanlabs/mcp/$($names.Artifact)/$($names.Version)/$($names.Artifact)-$($names.Version).zip"
    Get-Artifact $namesUri $namesFile
    Assert-ZipEntry $namesFile 'methods.csv'
    Assert-ZipEntry $namesFile 'fields.csv'
    [pscustomobject][ordered]@{
        minecraftVersion = $version
        mappingVersion = if ($names.Artifact -eq 'mcp_stable') {
            'stable-' + (($names.Version -split '-', 2)[0])
        } else {
            'snapshot-' + (($names.Version -split '-', 2)[0])
        }
        mappingFormat = $mappingFormat
        srgArtifact = $srgArtifact
        srgCoordinate = $srgCoordinate
        srgEntry = $srgEntry
        srgSha1 = (Get-FileHash -LiteralPath $srgFile -Algorithm SHA1).Hash.ToLowerInvariant()
        namesArtifact = [string]$names.Artifact
        namesCoordinate = "de.oceanlabs.mcp:$($names.Artifact):$($names.Version)"
        namesSha1 = (Get-FileHash -LiteralPath $namesFile -Algorithm SHA1).Hash.ToLowerInvariant()
    }
}

$directory = Split-Path -Parent $Output
New-Item -ItemType Directory -Force -Path $directory | Out-Null
[ordered]@{
    schema = 1
    oldVanillaReleaseCount = @($matrix.combinations | Where-Object {
        $_.loader -eq 'vanilla' -and $_.minecraftVersion -match '^1\.'
    }).Count
    directProfileCount = $profiles.Count
    missingDirectProfileCount = $missing.Count
    missing = @($missing)
    profiles = @($profiles)
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $Output -Encoding UTF8
Write-Host "VANILLA MCP DIRECT: profiles=$($profiles.Count) missing=$($missing.Count) report=$Output"
