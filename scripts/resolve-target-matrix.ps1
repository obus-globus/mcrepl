[CmdletBinding()]
param(
    [string] $Output,
    [switch] $PassThru
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Output)) {
    $Output = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
}

function Get-StableMinecraftVersions($Manifest) {
    $versions = @()
    foreach ($entry in $Manifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $versions += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($versions.Count -eq 0 -or $versions[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
    }
    return $versions
}

function To-Set($Values, [string] $Property) {
    $set = @{}
    foreach ($value in @($Values)) { $set[[string]$value.$Property] = $true }
    return $set
}

function Select-LoaderVersion([string] $Endpoint) {
    $profiles = Invoke-RestMethod -Uri $Endpoint
    foreach ($profile in $profiles) {
        if ($profile.loader.stable) { return [string]$profile.loader.version }
    }
    if ($null -eq $profiles -or $profiles.Count -eq 0) { return $null }
    return [string]$profiles[0].loader.version
}

function Maven-Versions([string] $Uri) {
    [xml]$metadata = (Invoke-WebRequest -Uri $Uri).Content
    return @($metadata.metadata.versioning.versions.version | ForEach-Object { [string]$_ })
}

$mojang = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
$minecraftVersions = @(Get-StableMinecraftVersions $mojang)
$fabricGames = To-Set (Invoke-RestMethod -Uri 'https://meta.fabricmc.net/v2/versions/game') 'version'
$legacyGames = To-Set (Invoke-RestMethod -Uri 'https://meta.legacyfabric.net/v2/versions/game') 'version'
$forgePromotions = (Invoke-RestMethod -Uri `
    'https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json').promos
$forgeVersions = @(Maven-Versions `
    'https://maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml')
$neoForgeVersions = @(Maven-Versions `
    'https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml')
$neoForge1201Versions = @(Maven-Versions `
    'https://maven.neoforged.net/releases/net/neoforged/forge/maven-metadata.xml')

$rows = @()
foreach ($minecraft in $minecraftVersions) {
    $rows += [pscustomobject][ordered]@{
        minecraftVersion = $minecraft
        loader = 'vanilla'
        loaderVersion = $null
        artifactVersion = $null
        availabilitySource = 'mojang-release-manifest'
    }

    if ($fabricGames.ContainsKey($minecraft)) {
        $loaderVersion = Select-LoaderVersion `
            "https://meta.fabricmc.net/v2/versions/loader/$minecraft"
        if ($null -ne $loaderVersion) {
            $rows += [pscustomobject][ordered]@{
                minecraftVersion = $minecraft
                loader = 'fabric'
                loaderVersion = $loaderVersion
                artifactVersion = $null
                availabilitySource = 'fabric-meta'
            }
        }
    } elseif ($legacyGames.ContainsKey($minecraft)) {
        $loaderVersion = Select-LoaderVersion `
            "https://meta.legacyfabric.net/v2/versions/loader/$minecraft"
        if ($null -ne $loaderVersion) {
            $rows += [pscustomobject][ordered]@{
                minecraftVersion = $minecraft
                loader = 'legacy-fabric'
                loaderVersion = $loaderVersion
                artifactVersion = $null
                availabilitySource = 'legacy-fabric-meta'
            }
        }
    }

    $recommendedProperty = $forgePromotions.PSObject.Properties["$minecraft-recommended"]
    $latestProperty = $forgePromotions.PSObject.Properties["$minecraft-latest"]
    $forgeBuild = if ($null -ne $recommendedProperty) { [string]$recommendedProperty.Value }
        elseif ($null -ne $latestProperty) { [string]$latestProperty.Value } else { $null }
    $forgeCandidates = @($forgeVersions | Where-Object { $_.StartsWith("$minecraft-") })
    $forgeArtifact = if ($null -ne $forgeBuild) {
        $forgeCandidates | Where-Object {
            $_ -eq "$minecraft-$forgeBuild" -or $_ -eq "$minecraft-$forgeBuild-$minecraft"
        } | Select-Object -Last 1
    } else {
        $forgeCandidates | Select-Object -Last 1
    }
    if ($null -ne $forgeArtifact) {
        if ($null -eq $forgeBuild) {
            $forgeBuild = $forgeArtifact.Substring("$minecraft-".Length)
            if ($forgeBuild.EndsWith("-$minecraft")) {
                $forgeBuild = $forgeBuild.Substring(0, $forgeBuild.Length - $minecraft.Length - 1)
            }
        }
        $rows += [pscustomobject][ordered]@{
            minecraftVersion = $minecraft
            loader = 'forge'
            loaderVersion = $forgeBuild
            artifactVersion = [string]$forgeArtifact
            availabilitySource = if ($null -ne $recommendedProperty) {
                'forge-promotions-recommended'
            } else { 'forge-promotions-or-maven-latest' }
        }
    }

    $neoArtifact = $null
    $neoChannel = $null
    if ($minecraft -eq '1.20.1') {
        $neoCandidates = @($neoForge1201Versions |
            Where-Object { $_.StartsWith('1.20.1-') })
    } else {
        $parts = $minecraft.Split('.')
        $neoPrefix = if ($parts[0] -eq '1' -and $parts.Length -ge 2) {
            "$($parts[1]).$(if ($parts.Length -ge 3) { $parts[2] } else { '0' })."
        } elseif ($parts.Length -ge 2) {
            "$minecraft$(if ($parts.Length -eq 2) { '.0' } else { '' })."
        } else { $null }
        if ($null -ne $neoPrefix) {
            $neoCandidates = @($neoForgeVersions | Where-Object { $_.StartsWith($neoPrefix) })
        }
    }
    if ($null -ne $neoCandidates) {
        $neoArtifact = $neoCandidates | Where-Object { $_ -notmatch '[A-Za-z]' } |
            Select-Object -Last 1
        if ($null -ne $neoArtifact) {
            $neoChannel = 'stable'
        } else {
            # NeoForge commonly publishes only beta loader builds during the lifetime of an
            # otherwise stable Minecraft release. Those are available loader combinations; alpha,
            # snapshot, pre-release, and release-candidate artifacts remain outside this contract.
            $neoArtifact = $neoCandidates | Where-Object { $_ -match '-beta$' } |
                Select-Object -Last 1
            if ($null -ne $neoArtifact) { $neoChannel = 'beta' }
        }
    }
    if ($null -ne $neoArtifact) {
        $rows += [pscustomobject][ordered]@{
            minecraftVersion = $minecraft
            loader = 'neoforge'
            loaderVersion = [string]$neoArtifact
            artifactVersion = [string]$neoArtifact
            loaderChannel = $neoChannel
            availabilitySource = "neoforge-maven-$neoChannel"
        }
    }
}

$counts = [ordered]@{}
foreach ($group in ($rows | Group-Object loader)) { $counts[$group.Name] = $group.Count }
$result = [ordered]@{
    schema = 1
    generatedAt = [DateTime]::UtcNow.ToString('o')
    supportFloor = '1.7.10'
    stableMinecraftReleaseCount = $minecraftVersions.Count
    combinationCount = $rows.Count
    countsByLoader = $counts
    combinations = $rows
}

$parent = Split-Path -Parent $Output
New-Item -ItemType Directory -Force -Path $parent | Out-Null
$json = $result | ConvertTo-Json -Depth 6
$json | Set-Content -LiteralPath $Output -Encoding UTF8
Write-Host "TARGET MATRIX: $Output"
Write-Host "Minecraft=$($minecraftVersions.Count) combinations=$($rows.Count) loaders=$($counts | ConvertTo-Json -Compress)"
if ($PassThru) { $json }
