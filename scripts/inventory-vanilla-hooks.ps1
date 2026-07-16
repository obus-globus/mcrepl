[CmdletBinding()]
param(
    [string[]] $MinecraftVersion = @(
        '1.7.10', '1.8.9', '1.12.2', '1.13.2', '1.16.5',
        '1.17.1', '1.20.1', '1.21.4', '26.2'
    ),
    [switch] $PassThru
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $projectRoot 'build\hook-inventory\jars'
$manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
New-Item -ItemType Directory -Force -Path $cache | Out-Null

function Resolve-ServerJar([string] $Version) {
    $entry = $manifest.versions | Where-Object id -eq $Version | Select-Object -First 1
    if ($null -eq $entry) { throw "Minecraft $Version is absent from the official version manifest." }
    $metadata = Invoke-RestMethod -Uri $entry.url
    if ($null -eq $metadata.downloads.server) { throw "Minecraft $Version has no official server download." }

    $owned = Join-Path $projectRoot ".servers\vanilla-$Version\server.jar"
    if (Test-Path -LiteralPath $owned -PathType Leaf) {
        $ownedHash = (Get-FileHash -LiteralPath $owned -Algorithm SHA1).Hash
        if ($ownedHash -eq $metadata.downloads.server.sha1.ToUpperInvariant()) { return $owned }
    }

    $destination = Join-Path $cache "minecraft-$Version-server.jar"
    if ((Test-Path -LiteralPath $destination -PathType Leaf) -and
        (Get-FileHash -LiteralPath $destination -Algorithm SHA1).Hash -eq
            $metadata.downloads.server.sha1.ToUpperInvariant()) {
        return $destination
    }
    Remove-Item -LiteralPath $destination -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading official Minecraft $Version server"
    Invoke-WebRequest -Uri $metadata.downloads.server.url -OutFile $destination
    $actual = (Get-FileHash -LiteralPath $destination -Algorithm SHA1).Hash
    if ($actual -ne $metadata.downloads.server.sha1.ToUpperInvariant()) {
        throw "SHA-1 mismatch for Minecraft $Version server: $actual"
    }
    return $destination
}

$inputs = @()
foreach ($version in $MinecraftVersion) {
    $jar = Resolve-ServerJar $version
    $inputs += "$version=$([IO.Path]::GetFullPath($jar))"
}

& (Join-Path $projectRoot 'gradlew.bat') -p $projectRoot inventoryHookCatalog `
    "-PhookInventory=$($inputs -join ',')"
if ($LASTEXITCODE -ne 0) { throw "Hook inventory Gradle task exited $LASTEXITCODE" }

$report = Join-Path $projectRoot 'build\reports\hook-inventory.json'
Write-Host "REPORT: $report"
if ($PassThru) { Get-Content -LiteralPath $report -Raw }
