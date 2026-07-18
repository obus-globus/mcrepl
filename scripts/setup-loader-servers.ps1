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
$versionManifest = $null
$targetMatrix = $null

function Get-TargetMatrix {
    if ($null -eq $script:targetMatrix) {
        $matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
        if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
            & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
        }
        $script:targetMatrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
    }
    return $script:targetMatrix
}

if ($null -eq $Profile -or $Profile.Count -eq 0) {
    $Profile = @((Get-TargetMatrix).combinations | ForEach-Object {
        "$($_.loader)-$($_.minecraftVersion)"
    })
}

function Get-TargetCombination([string] $Loader, [string] $MinecraftVersion) {
    $matches = @((Get-TargetMatrix).combinations | Where-Object {
        $_.loader -eq $Loader -and $_.minecraftVersion -eq $MinecraftVersion
    })
    if ($matches.Count -ne 1) {
        throw "The target matrix contains $($matches.Count) $Loader combination(s) for Minecraft $MinecraftVersion."
    }
    return $matches[0]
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
    $checksumFile = "$Destination.sha1"
    if ((Test-Path -LiteralPath $Destination -PathType Leaf) -and
        (Test-Path -LiteralPath $checksumFile -PathType Leaf)) {
        $cached = (Get-Content -LiteralPath $checksumFile -Raw).Trim()
        if ($cached -match '^[0-9A-Fa-f]{40}$') {
            Download-VerifiedArtifact $Uri $Destination $cached
            return
        }
    }
    $checksumResponse = Invoke-WebRequest -Uri "$Uri.sha1"
    $checksumText = if ($checksumResponse.Content -is [byte[]]) {
        [Text.Encoding]::ASCII.GetString($checksumResponse.Content)
    } else {
        [string]$checksumResponse.Content
    }
    $expected = ($checksumText -split '\s+')[0]
    if ($expected -notmatch '^[0-9A-Fa-f]{40}$') {
        throw "Invalid SHA-1 response for $Uri"
    }
    Download-VerifiedArtifact $Uri $Destination $expected
    Set-Content -LiteralPath $checksumFile -Value $expected.ToLowerInvariant() -Encoding ASCII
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

function Install-LegacyFabricServer(
    [string] $MinecraftVersion,
    [string] $LoaderVersion,
    [string] $ServerDirectory) {
    Install-VanillaServer $MinecraftVersion $ServerDirectory
    $profile = Invoke-RestMethod -Uri `
        "https://meta.legacyfabric.net/v2/versions/loader/$MinecraftVersion/$LoaderVersion"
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

function Write-LaunchMetadata(
    [string] $Directory,
    [string] $Loader,
    [string] $MinecraftVersion,
    [string] $LoaderVersion,
    [string[]] $Arguments) {
    [ordered]@{
        schema = 1
        loader = $Loader
        minecraftVersion = $MinecraftVersion
        loaderVersion = $LoaderVersion
        arguments = @($Arguments)
    } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath `
        (Join-Path $Directory 'mcrepl-launch.json') -Encoding UTF8
}

function Install-ForgeServer(
    [string] $MinecraftVersion,
    [string] $LoaderVersion,
    [string] $ArtifactVersion,
    [string] $ServerDirectory,
    [string] $Java) {
    $installer = Join-Path $downloads "forge-$ArtifactVersion-installer.jar"
    $uri = "https://maven.minecraftforge.net/net/minecraftforge/forge/$ArtifactVersion/forge-$ArtifactVersion-installer.jar"
    Download-Artifact $uri $installer

    $relativeArgs = "libraries/net/minecraftforge/forge/$ArtifactVersion/win_args.txt"
    $argsFile = Join-Path $ServerDirectory ($relativeArgs -replace '/', [IO.Path]::DirectorySeparatorChar)
    $universalName = "forge-$ArtifactVersion-universal.jar"
    $plainName = "forge-$ArtifactVersion.jar"
    $shimName = "forge-$ArtifactVersion-shim.jar"
    $universal = Join-Path $ServerDirectory $universalName
    $plain = Join-Path $ServerDirectory $plainName
    $shim = Join-Path $ServerDirectory $shimName
    if (-not (Test-Path -LiteralPath $argsFile -PathType Leaf) -and
        -not (Test-Path -LiteralPath $universal -PathType Leaf) -and
        -not (Test-Path -LiteralPath $plain -PathType Leaf) -and
        -not (Test-Path -LiteralPath $shim -PathType Leaf)) {
        Push-Location $ServerDirectory
        try { & $Java -jar $installer --installServer }
        finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw "Forge $ArtifactVersion installer exited $LASTEXITCODE" }
    }

    if (Test-Path -LiteralPath $argsFile -PathType Leaf) {
        Write-LaunchMetadata $ServerDirectory 'forge' $MinecraftVersion $LoaderVersion @(
            '@user_jvm_args.txt', "@$relativeArgs", 'nogui')
    } elseif (Test-Path -LiteralPath $universal -PathType Leaf) {
        Write-LaunchMetadata $ServerDirectory 'forge' $MinecraftVersion $LoaderVersion @(
            '-jar', $universalName, 'nogui')
    } elseif (Test-Path -LiteralPath $plain -PathType Leaf) {
        Write-LaunchMetadata $ServerDirectory 'forge' $MinecraftVersion $LoaderVersion @(
            '-jar', $plainName, 'nogui')
    } elseif (Test-Path -LiteralPath $shim -PathType Leaf) {
        Write-LaunchMetadata $ServerDirectory 'forge' $MinecraftVersion $LoaderVersion @(
            '-jar', $shimName, 'nogui')
    } else {
        throw "Forge $ArtifactVersion installer produced no supported Windows launch target."
    }
}

function Install-NeoForgeServer(
    [string] $MinecraftVersion,
    [string] $ArtifactVersion,
    [string] $ServerDirectory,
    [string] $Java) {
    $legacyCoordinate = $MinecraftVersion -eq '1.20.1'
    $artifactName = if ($legacyCoordinate) { 'forge' } else { 'neoforge' }
    $groupPath = if ($legacyCoordinate) { 'net/neoforged/forge' } else { 'net/neoforged/neoforge' }
    $installer = Join-Path $downloads "$artifactName-$ArtifactVersion-installer.jar"
    $uri = "https://maven.neoforged.net/releases/$groupPath/$ArtifactVersion/$artifactName-$ArtifactVersion-installer.jar"
    Download-Artifact $uri $installer

    $relativeArgs = "libraries/$groupPath/$ArtifactVersion/win_args.txt"
    $argsFile = Join-Path $ServerDirectory ($relativeArgs -replace '/', [IO.Path]::DirectorySeparatorChar)
    if (-not (Test-Path -LiteralPath $argsFile -PathType Leaf)) {
        Push-Location $ServerDirectory
        try { & $Java -jar $installer --installServer }
        finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw "NeoForge $ArtifactVersion installer exited $LASTEXITCODE" }
    }
    if (-not (Test-Path -LiteralPath $argsFile -PathType Leaf)) {
        throw "NeoForge $ArtifactVersion installer did not create $relativeArgs"
    }
    Write-LaunchMetadata $ServerDirectory 'neoforge' $MinecraftVersion $ArtifactVersion @(
        '@user_jvm_args.txt', "@$relativeArgs", 'nogui')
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
        Write-LaunchMetadata $server 'none' $minecraftVersion $null @('-jar', 'server.jar', 'nogui')
    }
    elseif ($name.StartsWith('legacy-fabric-')) {
        [void](Resolve-Java $Java8 'Java 8')
        $minecraftVersion = $name.Substring('legacy-fabric-'.Length)
        $target = Get-TargetCombination 'legacy-fabric' $minecraftVersion
        Install-LegacyFabricServer $minecraftVersion ([string]$target.loaderVersion) $server
        Write-LaunchMetadata $server 'fabric' $minecraftVersion ([string]$target.loaderVersion) `
            @('-jar', 'fabric-server-launch.jar', 'nogui')
    }
    elseif ($name.StartsWith('fabric-')) {
        $minecraftVersion = $name.Substring('fabric-'.Length)
        $java = Resolve-MinecraftJava $minecraftVersion
        $target = Get-TargetCombination 'fabric' $minecraftVersion
        $loaderVersion = [string]$target.loaderVersion
        $installer = Join-Path $downloads "fabric-installer-$fabricInstallerVersion.jar"
        $uri = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/$fabricInstallerVersion/fabric-installer-$fabricInstallerVersion.jar"
        Download-Artifact $uri $installer
        $installedTarget = $null
        $launchMetadata = Join-Path $server 'mcrepl-launch.json'
        if (Test-Path -LiteralPath $launchMetadata -PathType Leaf) {
            $installedTarget = Get-Content -LiteralPath $launchMetadata -Raw | ConvertFrom-Json
        }
        if (-not (Test-Path -LiteralPath (Join-Path $server 'fabric-server-launch.jar')) -or
            $null -eq $installedTarget -or $installedTarget.loader -ne 'fabric' -or
            $installedTarget.minecraftVersion -ne $minecraftVersion -or
            $installedTarget.loaderVersion -ne $loaderVersion) {
            & $java -jar $installer server -mcversion $minecraftVersion -loader $loaderVersion -dir $server -downloadMinecraft
            if ($LASTEXITCODE -ne 0) { throw "Fabric installer exited $LASTEXITCODE" }
        }
        Write-LaunchMetadata $server 'fabric' $minecraftVersion $loaderVersion `
            @('-jar', 'fabric-server-launch.jar', 'nogui')
    }
    elseif ($name.StartsWith('neoforge-')) {
        $minecraftVersion = $name.Substring('neoforge-'.Length)
        $java = Resolve-MinecraftJava $minecraftVersion
        $target = Get-TargetCombination 'neoforge' $minecraftVersion
        Install-NeoForgeServer $minecraftVersion ([string]$target.artifactVersion) $server $java
    }
    elseif ($name.StartsWith('forge-')) {
        $minecraftVersion = $name.Substring('forge-'.Length)
        $java = Resolve-MinecraftJava $minecraftVersion
        $target = Get-TargetCombination 'forge' $minecraftVersion
        Install-ForgeServer $minecraftVersion ([string]$target.loaderVersion) `
            ([string]$target.artifactVersion) $server $java
    }
    else {
        throw "Unhandled profile: $name"
    }

    Write-ServerPolicy $server
    Write-Host "READY: $name at $server"
}
