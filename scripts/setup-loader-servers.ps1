[CmdletBinding()]
param(
    [ValidateSet('vanilla-26.2', 'vanilla-1.17.1', 'vanilla-1.16.5', 'vanilla-1.12.2',
        'vanilla-1.7.10', 'fabric-26.2', 'forge-26.2', 'fabric-1.21.4', 'forge-1.20.1',
        'forge-1.16.5', 'forge-1.13.2', 'forge-1.12.2', 'forge-1.8.9', 'forge-1.7.10')]
    [string[]] $Profile = @('vanilla-26.2', 'vanilla-1.17.1', 'vanilla-1.16.5', 'vanilla-1.12.2',
        'vanilla-1.7.10', 'fabric-26.2', 'forge-26.2', 'fabric-1.21.4', 'forge-1.20.1',
        'forge-1.16.5', 'forge-1.13.2', 'forge-1.12.2', 'forge-1.8.9', 'forge-1.7.10'),
    [string] $Java8,
    [string] $Java17,
    [string] $Java21,
    [string] $Java25
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$serversRoot = Join-Path $projectRoot '.servers'
$downloads = Join-Path $serversRoot 'downloads'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null

$fabricInstallerVersion = '1.1.0'
$fabricLoaderVersion = '0.17.2'
$fabricCurrentLoaderVersion = '0.19.3'
$forgeModernVersion = '1.20.1-47.4.2'
$forgeCurrentVersion = '26.2-65.0.4'
$forge116Version = '1.16.5-36.2.42'
$forge113Version = '1.13.2-25.0.223'
$forge112Version = '1.12.2-14.23.5.2859'
$forge18Version = '1.8.9-11.15.1.2318-1.8.9'
$forgeLegacyVersion = '1.7.10-10.13.4.1614-1.7.10'
$versionManifest = $null

function Resolve-Java([string] $Value, [string] $Label) {
    if ([string]::IsNullOrWhiteSpace($Value)) {
        throw "$Label is required. Pass the path to its java.exe (or JDK directory)."
    }
    $candidate = $Value
    if (Test-Path -LiteralPath $candidate -PathType Container) {
        $candidate = Join-Path $candidate 'bin\java.exe'
    }
    if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
        throw "$Label executable not found: $candidate"
    }
    return (Resolve-Path -LiteralPath $candidate).Path
}

function Download-VerifiedArtifact([string] $Uri, [string] $Destination, [string] $Expected) {
    $expected = $Expected.Trim().ToUpperInvariant()
    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        $existing = (Get-FileHash -Algorithm SHA1 -LiteralPath $Destination).Hash
        if ($existing -eq $expected) { return }
        Remove-Item -LiteralPath $Destination -Force
    }

    $partial = "$Destination.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading $Uri"
    Invoke-WebRequest -Uri $Uri -OutFile $partial
    $actual = (Get-FileHash -Algorithm SHA1 -LiteralPath $partial).Hash
    if ($expected -ne $actual) {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
        throw "SHA-1 mismatch for $Destination"
    }
    Move-Item -LiteralPath $partial -Destination $Destination
}

function Download-Artifact([string] $Uri, [string] $Destination) {
    $checksumResponse = Invoke-WebRequest -Uri "$Uri.sha1"
    $checksumText = if ($checksumResponse.Content -is [byte[]]) {
        [Text.Encoding]::ASCII.GetString($checksumResponse.Content)
    } else {
        [string]$checksumResponse.Content
    }
    $expected = ($checksumText -split '\s+')[0]
    Download-VerifiedArtifact $Uri $Destination $expected
}

function Install-VanillaServer([string] $MinecraftVersion, [string] $ServerDirectory) {
    if ($null -eq $script:versionManifest) {
        $script:versionManifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    }
    $versionEntry = $script:versionManifest.versions | Where-Object id -eq $MinecraftVersion | Select-Object -First 1
    if ($null -eq $versionEntry) {
        throw "Minecraft $MinecraftVersion is absent from the official version manifest."
    }
    $version = Invoke-RestMethod -Uri $versionEntry.url
    Download-VerifiedArtifact $version.downloads.server.url (Join-Path $ServerDirectory 'server.jar') `
        $version.downloads.server.sha1
    if ($null -ne $version.downloads.server_mappings) {
        $mapping = Join-Path $downloads "minecraft-$MinecraftVersion-server-mappings.txt"
        Download-VerifiedArtifact $version.downloads.server_mappings.url $mapping `
            $version.downloads.server_mappings.sha1
    }
}

function Write-ServerPolicy([string] $Directory) {
    Set-Content -LiteralPath (Join-Path $Directory 'eula.txt') -Encoding ASCII -Value @(
        '# Accepted for the isolated mcREPL test servers.'
        'eula=true'
    )
    Set-Content -LiteralPath (Join-Path $Directory 'server.properties') -Encoding ASCII -Value @(
        'online-mode=false'
        'server-port=0'
        'level-name=mcrepl-test-world'
        'max-tick-time=-1'
        'view-distance=2'
        'simulation-distance=2'
    )
    New-Item -ItemType Directory -Force -Path (Join-Path $Directory 'mods') | Out-Null
}

foreach ($name in $Profile) {
    $server = Join-Path $serversRoot $name
    New-Item -ItemType Directory -Force -Path $server | Out-Null

    if ($name.StartsWith('vanilla-')) {
        $minecraftVersion = $name.Substring('vanilla-'.Length)
        if ($name -eq 'vanilla-26.2') {
            [void](Resolve-Java $Java25 'Java 25')
        } elseif ($name -eq 'vanilla-1.17.1') {
            [void](Resolve-Java $Java17 'Java 17')
        } else {
            [void](Resolve-Java $Java8 'Java 8')
        }
        Install-VanillaServer $minecraftVersion $server
    }
    elseif ($name -eq 'fabric-26.2' -or $name -eq 'fabric-1.21.4') {
        $isCurrent = $name -eq 'fabric-26.2'
        $java = if ($isCurrent) { Resolve-Java $Java25 'Java 25' } else { Resolve-Java $Java21 'Java 21' }
        $minecraftVersion = if ($isCurrent) { '26.2' } else { '1.21.4' }
        $loaderVersion = if ($isCurrent) { $fabricCurrentLoaderVersion } else { $fabricLoaderVersion }
        $installer = Join-Path $downloads "fabric-installer-$fabricInstallerVersion.jar"
        $uri = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/$fabricInstallerVersion/fabric-installer-$fabricInstallerVersion.jar"
        Download-Artifact $uri $installer
        if (-not (Test-Path -LiteralPath (Join-Path $server 'fabric-server-launch.jar'))) {
            & $java -jar $installer server -mcversion $minecraftVersion -loader $loaderVersion -dir $server -downloadMinecraft
            if ($LASTEXITCODE -ne 0) { throw "Fabric installer exited $LASTEXITCODE" }
        }
    }
    elseif ($name -eq 'forge-26.2' -or $name -eq 'forge-1.20.1') {
        $isCurrent = $name -eq 'forge-26.2'
        $java = if ($isCurrent) { Resolve-Java $Java25 'Java 25' } else { Resolve-Java $Java17 'Java 17' }
        $forgeVersion = if ($isCurrent) { $forgeCurrentVersion } else { $forgeModernVersion }
        $installer = Join-Path $downloads "forge-$forgeVersion-installer.jar"
        $uri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$forgeVersion/forge-$forgeVersion-installer.jar"
        Download-Artifact $uri $installer
        $argsFile = Join-Path $server "libraries\net\minecraftforge\forge\$forgeVersion\win_args.txt"
        if (-not (Test-Path -LiteralPath $argsFile)) {
            Push-Location $server
            try { & $java -jar $installer --installServer }
            finally { Pop-Location }
            if ($LASTEXITCODE -ne 0) { throw "Forge $forgeVersion installer exited $LASTEXITCODE" }
        }
    }
    elseif ($name -eq 'forge-1.16.5' -or $name -eq 'forge-1.13.2' -or
        $name -eq 'forge-1.12.2' -or $name -eq 'forge-1.8.9') {
        $java = Resolve-Java $Java8 'Java 8'
        $forgeVersion = switch ($name) {
            'forge-1.16.5' { $forge116Version }
            'forge-1.13.2' { $forge113Version }
            'forge-1.12.2' { $forge112Version }
            'forge-1.8.9' { $forge18Version }
        }
        $installer = Join-Path $downloads "forge-$forgeVersion-installer.jar"
        $uri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$forgeVersion/forge-$forgeVersion-installer.jar"
        Download-Artifact $uri $installer
        $launchJarName = if ($name -eq 'forge-1.8.9') {
            "forge-$forgeVersion-universal.jar"
        } else {
            "forge-$forgeVersion.jar"
        }
        $launchJar = Join-Path $server $launchJarName
        if (-not (Test-Path -LiteralPath $launchJar)) {
            Push-Location $server
            try { & $java -jar $installer --installServer }
            finally { Pop-Location }
            if ($LASTEXITCODE -ne 0) { throw "Forge $forgeVersion installer exited $LASTEXITCODE" }
        }
        if (-not (Test-Path -LiteralPath $launchJar -PathType Leaf)) {
            throw "Forge $forgeVersion installer did not create expected launch JAR: $launchJarName"
        }
    }
    elseif ($name -eq 'forge-1.7.10') {
        $java = Resolve-Java $Java8 'Java 8'
        $installer = Join-Path $downloads "forge-$forgeLegacyVersion-installer.jar"
        $uri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$forgeLegacyVersion/forge-$forgeLegacyVersion-installer.jar"
        Download-Artifact $uri $installer
        $universal = Join-Path $server "forge-$forgeLegacyVersion-universal.jar"
        if (-not (Test-Path -LiteralPath $universal)) {
            Push-Location $server
            try { & $java -jar $installer --installServer }
            finally { Pop-Location }
            if ($LASTEXITCODE -ne 0) { throw "Forge $forgeLegacyVersion installer exited $LASTEXITCODE" }
        }
    }
    else {
        throw "Unhandled profile: $name"
    }

    Write-ServerPolicy $server
    Write-Host "READY: $name at $server"
}
