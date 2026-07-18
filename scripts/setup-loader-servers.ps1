[CmdletBinding()]
param(
    [string[]] $Profile,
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
$legacyFabricLoaderVersion = '0.19.3'
$forgeModernVersion = '1.20.1-47.4.2'
$forgeCurrentVersion = '26.2-65.0.4'
$forge116Version = '1.16.5-36.2.42'
$forge113Version = '1.13.2-25.0.223'
$forge112Version = '1.12.2-14.23.5.2859'
$forge18Version = '1.8.9-11.15.1.2318-1.8.9'
$forgeLegacyVersion = '1.7.10-10.13.4.1614-1.7.10'
$versionManifest = $null

function Get-StableMinecraftVersions {
    if ($null -eq $script:versionManifest) {
        $script:versionManifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
    }
    $versions = @()
    foreach ($entry in $script:versionManifest.versions) {
        if ($entry.type -ne 'release') { continue }
        $versions += $entry.id
        if ($entry.id -eq '1.7.10') { break }
    }
    if ($versions.Count -eq 0 -or $versions[-1] -ne '1.7.10') {
        throw 'The official release manifest did not contain the 1.7.10 support floor.'
    }
    return $versions
}

if ($null -eq $Profile -or $Profile.Count -eq 0) {
    $Profile = @((Get-StableMinecraftVersions) | ForEach-Object { "vanilla-$_" }) + @(
        'legacy-fabric-1.7.10', 'legacy-fabric-1.12.2',
        'fabric-26.2', 'forge-26.2', 'fabric-1.21.4', 'forge-1.20.1',
        'forge-1.16.5', 'forge-1.13.2', 'forge-1.12.2', 'forge-1.8.9', 'forge-1.7.10'
    )
}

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
    $serverJar = Join-Path $ServerDirectory 'server.jar'
    $inventoryJar = Join-Path $projectRoot "build\hook-inventory\jars\minecraft-$MinecraftVersion-server.jar"
    if ((Test-Path -LiteralPath $inventoryJar -PathType Leaf) -and
        (Get-FileHash -LiteralPath $inventoryJar -Algorithm SHA1).Hash -eq
            $version.downloads.server.sha1.ToUpperInvariant()) {
        Copy-Item -LiteralPath $inventoryJar -Destination $serverJar -Force
    } else {
        Download-VerifiedArtifact $version.downloads.server.url $serverJar $version.downloads.server.sha1
    }
    if ($null -ne $version.downloads.server_mappings) {
        $mapping = Join-Path $downloads "minecraft-$MinecraftVersion-server-mappings.txt"
        Download-VerifiedArtifact $version.downloads.server_mappings.url $mapping `
            $version.downloads.server_mappings.sha1
    }
}

function Resolve-MinecraftJava([string] $MinecraftVersion) {
    if ($MinecraftVersion -match '^26\.') { return Resolve-Java $Java25 'Java 25' }
    $parts = $MinecraftVersion.Split('.')
    if ($parts.Length -lt 2 -or $parts[0] -ne '1') {
        throw "Cannot select a Java runtime for Minecraft $MinecraftVersion"
    }
    $minor = [int]$parts[1]
    $patch = if ($parts.Length -ge 3) { [int]$parts[2] } else { 0 }
    if ($minor -ge 21 -or ($minor -eq 20 -and $patch -ge 5)) {
        return Resolve-Java $Java21 'Java 21'
    }
    if ($minor -ge 17) { return Resolve-Java $Java17 'Java 17' }
    return Resolve-Java $Java8 'Java 8'
}

function Resolve-MavenArtifact([string] $Coordinate, [string] $Repository) {
    $parts = $Coordinate.Split(':')
    if ($parts.Length -ne 3) { throw "Unsupported Maven coordinate: $Coordinate" }
    $groupPath = $parts[0].Replace('.', '/')
    $relative = "$groupPath/$($parts[1])/$($parts[2])/$($parts[1])-$($parts[2]).jar"
    return [pscustomobject]@{
        Relative = $relative
        Uri = $Repository.TrimEnd('/') + '/' + $relative
    }
}

function Format-ManifestAttribute([string] $Name, [string] $Value) {
    $lines = [Collections.Generic.List[string]]::new()
    $line = "${Name}:"
    foreach ($token in $Value.Split(' ', [StringSplitOptions]::RemoveEmptyEntries)) {
        $candidate = "$line $token"
        if ([Text.Encoding]::UTF8.GetByteCount($candidate) -gt 70 -and $line -ne "${Name}:") {
            # Continuation lines are concatenated by the JAR manifest parser;
            # preserve the token separator at the fold boundary.
            $lines.Add("$line ")
            $line = " $token"
        } else {
            $line = $candidate
        }
    }
    $lines.Add($line)
    return $lines
}

function Write-FabricServerLauncher(
    [string] $ServerDirectory,
    [string[]] $ClassPath,
    [string] $KnotMainClass) {
    $launcher = Join-Path $ServerDirectory 'fabric-server-launch.jar'
    $manifestLines = [Collections.Generic.List[string]]::new()
    $manifestLines.Add('Manifest-Version: 1.0')
    foreach ($line in (Format-ManifestAttribute 'Main-Class' `
        'net.fabricmc.loader.impl.launch.server.FabricServerLauncher')) { $manifestLines.Add($line) }
    foreach ($line in (Format-ManifestAttribute 'Class-Path' ($ClassPath -join ' '))) {
        $manifestLines.Add($line)
    }
    $manifest = ($manifestLines -join "`r`n") + "`r`n`r`n"
    $launchProperties = "launch.mainClass=$KnotMainClass`n"

    Add-Type -AssemblyName System.IO.Compression
    $stream = [IO.File]::Open($launcher, [IO.FileMode]::Create, [IO.FileAccess]::ReadWrite)
    try {
        $archive = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            foreach ($entryValue in @(
                [pscustomobject]@{ Name = 'META-INF/MANIFEST.MF'; Text = $manifest },
                [pscustomobject]@{ Name = 'fabric-server-launch.properties'; Text = $launchProperties }
            )) {
                $entry = $archive.CreateEntry($entryValue.Name, [IO.Compression.CompressionLevel]::Optimal)
                $writer = [IO.StreamWriter]::new($entry.Open(), [Text.UTF8Encoding]::new($false))
                try { $writer.Write($entryValue.Text) } finally { $writer.Dispose() }
            }
        } finally { $archive.Dispose() }
    } finally { $stream.Dispose() }
    Set-Content -LiteralPath (Join-Path $ServerDirectory 'fabric-server-launcher.properties') `
        -Encoding ASCII -Value 'serverJar=server.jar'
}

function Install-LegacyFabricServer([string] $MinecraftVersion, [string] $ServerDirectory) {
    Install-VanillaServer $MinecraftVersion $ServerDirectory
    $profile = Invoke-RestMethod -Uri `
        "https://meta.legacyfabric.net/v2/versions/loader/$MinecraftVersion/$legacyFabricLoaderVersion"
    $classPath = [Collections.Generic.List[string]]::new()
    foreach ($library in @($profile.launcherMeta.libraries.common)) {
        $artifact = Resolve-MavenArtifact $library.name $library.url
        $destination = Join-Path $ServerDirectory ("libraries/" + $artifact.Relative)
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destination) | Out-Null
        Download-VerifiedArtifact $artifact.Uri $destination $library.sha1
        $classPath.Add(("libraries/" + $artifact.Relative))
    }
    foreach ($coordinate in @($profile.intermediary.maven, $profile.loader.maven)) {
        $repository = if ($coordinate.StartsWith('net.legacyfabric:')) {
            'https://maven.legacyfabric.net/'
        } else {
            'https://maven.fabricmc.net/'
        }
        $artifact = Resolve-MavenArtifact $coordinate $repository
        $destination = Join-Path $ServerDirectory ("libraries/" + $artifact.Relative)
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destination) | Out-Null
        Download-Artifact $artifact.Uri $destination
        $classPath.Add(("libraries/" + $artifact.Relative))
    }
    Write-FabricServerLauncher $ServerDirectory $classPath $profile.launcherMeta.mainClass.server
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
        [void](Resolve-MinecraftJava $minecraftVersion)
        Install-VanillaServer $minecraftVersion $server
    }
    elseif ($name.StartsWith('legacy-fabric-')) {
        [void](Resolve-Java $Java8 'Java 8')
        $minecraftVersion = $name.Substring('legacy-fabric-'.Length)
        Install-LegacyFabricServer $minecraftVersion $server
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
