[CmdletBinding()]
param(
    [string[]] $MinecraftVersion,
    [switch] $AllowIncomplete,
    [switch] $PassThru
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $projectRoot 'build\client-hook-inventory'
$jars = Join-Path $cache 'jars'
$mappings = Join-Path $cache 'mappings'
$manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
New-Item -ItemType Directory -Force -Path $jars, $mappings | Out-Null

if ($null -eq $MinecraftVersion -or $MinecraftVersion.Count -eq 0) {
    $MinecraftVersion = @()
    foreach ($entry in $manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $MinecraftVersion += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($MinecraftVersion.Count -eq 0 -or $MinecraftVersion[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
    }
}

function Download-Verified([object] $Download, [string] $Destination) {
    $expected = ([string]$Download.sha1).ToUpperInvariant()
    if ((Test-Path -LiteralPath $Destination -PathType Leaf) -and
        (Get-FileHash -LiteralPath $Destination -Algorithm SHA1).Hash -eq $expected) {
        return
    }
    Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading $($Download.url)"
    Invoke-WebRequest -Uri $Download.url -OutFile $Destination
    $actual = (Get-FileHash -LiteralPath $Destination -Algorithm SHA1).Hash
    if ($actual -ne $expected) { throw "SHA-1 mismatch for $Destination`: $actual" }
}

function Download-MavenVerified([string] $Uri, [string] $Destination) {
    $algorithm = 'SHA256'
    try {
        $expected = ([string](Invoke-RestMethod -Uri "$Uri.sha256")).Trim().Split(' ')[0]
    }
    catch {
        $algorithm = 'SHA1'
        try { $expected = ([string](Invoke-RestMethod -Uri "$Uri.sha1")).Trim().Split(' ')[0] }
        catch { return $false }
    }
    $expected = $expected.ToUpperInvariant()
    if ((Test-Path -LiteralPath $Destination -PathType Leaf) -and
        (Get-FileHash -LiteralPath $Destination -Algorithm $algorithm).Hash -eq $expected) {
        return $true
    }
    Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
    try { Invoke-WebRequest -Uri $Uri -OutFile $Destination }
    catch {
        Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
        return $false
    }
    $actual = (Get-FileHash -LiteralPath $Destination -Algorithm $algorithm).Hash
    if ($actual -ne $expected) { throw "$algorithm mismatch for $Destination`: $actual" }
    return $true
}

function Resolve-LegacyMavenUri([string] $Coordinate, [string] $Classifier) {
    $parts = $Coordinate.Split(':')
    if ($parts.Count -ne 3) { throw "Unexpected Legacy Fabric Maven coordinate: $Coordinate" }
    $groupPath = $parts[0].Replace('.', '/')
    $suffix = if ([string]::IsNullOrWhiteSpace($Classifier)) { '' } else { "-$Classifier" }
    return "https://repo.legacyfabric.net/legacyfabric/$groupPath/$($parts[1])/$($parts[2])/$($parts[1])-$($parts[2])$suffix.jar"
}

$versions = @()
foreach ($version in $MinecraftVersion) {
    $entry = $manifest.versions | Where-Object id -eq $version | Select-Object -First 1
    if ($null -eq $entry) { throw "Minecraft $version is absent from the official version manifest." }
    $metadata = Invoke-RestMethod -Uri $entry.url
    if ($null -eq $metadata.downloads.client) { throw "Minecraft $version has no official client download." }
    $jar = Join-Path $jars "minecraft-$version-client.jar"
    Download-Verified $metadata.downloads.client $jar

    $mappingKind = 'unavailable'
    $mappingFile = $null
    $namedMappingFile = $null
    if ($null -ne $metadata.downloads.client_mappings) {
        $mappingKind = 'mojang-proguard'
        $mappingFile = Join-Path $mappings "minecraft-$version-client.txt"
        Download-Verified $metadata.downloads.client_mappings $mappingFile
    } elseif ($version -match '^(?:2[6-9]|[3-9][0-9])\.') {
        $mappingKind = 'identity'
    } else {
        try {
            $intermediaryRecord = (Invoke-RestMethod -Uri `
                "https://meta.legacyfabric.net/v2/versions/intermediary/$version")[0]
            $yarnRecord = (Invoke-RestMethod -Uri `
                "https://meta.legacyfabric.net/v2/versions/yarn/$version")[0]
            $intermediaryCoordinate = [string]$intermediaryRecord.maven
            $yarnCoordinate = [string]$yarnRecord.maven
            if (-not [string]::IsNullOrWhiteSpace($intermediaryCoordinate) -and
                -not [string]::IsNullOrWhiteSpace($yarnCoordinate)) {
                $legacyUri = Resolve-LegacyMavenUri $intermediaryCoordinate $null
                $yarnUri = Resolve-LegacyMavenUri $yarnCoordinate 'v2'
                $legacyFile = Join-Path $mappings "legacy-intermediary-$version-meta.jar"
                $yarnVersion = $yarnCoordinate.Split(':')[2]
                $yarnFile = Join-Path $mappings "legacy-yarn-$($version)-$($yarnVersion.Replace('+', '_')).jar"
                if ((Download-MavenVerified $legacyUri $legacyFile) -and
                    (Download-MavenVerified $yarnUri $yarnFile)) {
                    $mappingKind = 'legacy-yarn'
                    $mappingFile = $legacyFile
                    $namedMappingFile = $yarnFile
                }
            }
        }
        catch { Write-Verbose "No paired Legacy Fabric mappings for $version`: $($_.Exception.Message)" }
    }
    if ($mappingKind -eq 'unavailable') { $mappingKind = 'catalog-structural' }
    $versions += [ordered]@{
        label = $version
        source = [IO.Path]::GetFullPath($jar)
        mappingKind = $mappingKind
        mappings = if ($null -eq $mappingFile) { $null } else { [IO.Path]::GetFullPath($mappingFile) }
        namedMappings = if ($null -eq $namedMappingFile) { $null } else { [IO.Path]::GetFullPath($namedMappingFile) }
    }
}

$input = Join-Path $cache 'input.json'
[ordered]@{ versions = $versions } | ConvertTo-Json -Depth 5 |
    Set-Content -LiteralPath $input -Encoding UTF8

& (Join-Path $projectRoot 'gradlew.bat') -p $projectRoot inventoryClientHookCatalog `
    "-PclientHookInventoryInput=$input"
if ($LASTEXITCODE -ne 0) { throw "Client hook inventory Gradle task exited $LASTEXITCODE" }

$report = Join-Path $projectRoot 'build\reports\client-hook-inventory.json'
$reportText = Get-Content -LiteralPath $report -Raw
$inventory = $reportText | ConvertFrom-Json
Write-Host "REPORT: $report"
Write-Host "Resolved mappings: $($inventory.mappingResolved)/$($inventory.total); exact hook support: $($inventory.supported)/$($inventory.total)"
if (-not $AllowIncomplete -and [int]$inventory.supported -ne [int]$inventory.total) {
    $failures = @($inventory.versions | Where-Object status -ne 'supported' |
        ForEach-Object { "$($_.label)=$($_.status)" })
    throw "Client hook inventory supports $($inventory.supported)/$($inventory.total): $($failures -join ', ')"
}
if ($PassThru) { $reportText }
