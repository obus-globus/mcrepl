[CmdletBinding()]
param(
    [ValidateSet('forge', 'neoforge')]
    [string] $Loader = 'forge',
    [Parameter(Mandatory = $true)] [string] $Version,
    [string] $LoaderVersion,
    [string] $ArtifactVersion,
    [Parameter(Mandatory = $true)] [string] $Java,
    [string] $InstallerJava = $Java,
    [switch] $IncludeAssets
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$clientsRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot '.clients'))
$baseClient = [IO.Path]::GetFullPath((Join-Path $clientsRoot "vanilla-$Version"))
$client = [IO.Path]::GetFullPath((Join-Path $clientsRoot "$Loader-$Version"))
if (-not $client.StartsWith($clientsRoot + [IO.Path]::DirectorySeparatorChar,
    [StringComparison]::OrdinalIgnoreCase)) {
    throw "Client directory escapes the isolated client root: $client"
}
if (Test-Path -LiteralPath $Java -PathType Container) { $Java = Join-Path $Java 'bin\java.exe' }
if (-not (Test-Path -LiteralPath $Java -PathType Leaf)) { throw "Java executable not found: $Java" }
if (Test-Path -LiteralPath $InstallerJava -PathType Container) {
    $InstallerJava = Join-Path $InstallerJava 'bin\java.exe'
}
if (-not (Test-Path -LiteralPath $InstallerJava -PathType Leaf)) {
    throw "Installer Java executable not found: $InstallerJava"
}

$matrixFile = Join-Path $projectRoot 'build\reports\target-release-matrix.json'
if (-not (Test-Path -LiteralPath $matrixFile -PathType Leaf)) {
    & (Join-Path $PSScriptRoot 'resolve-target-matrix.ps1') -Output $matrixFile
}
$matrix = Get-Content -LiteralPath $matrixFile -Raw | ConvertFrom-Json
$target = @($matrix.combinations | Where-Object {
    $_.loader -eq $Loader -and $_.minecraftVersion -eq $Version
})
if ($target.Count -ne 1) {
    throw "The generated target matrix contains $($target.Count) $Loader targets for Minecraft $Version."
}
if ([string]::IsNullOrWhiteSpace($LoaderVersion)) {
    $LoaderVersion = [string]$target[0].loaderVersion
}
if ([string]::IsNullOrWhiteSpace($ArtifactVersion)) {
    $ArtifactVersion = [string]$target[0].artifactVersion
}
if ($LoaderVersion -ne [string]$target[0].loaderVersion -or
    $ArtifactVersion -ne [string]$target[0].artifactVersion) {
    throw "$Loader $Version requires generated Loader $($target[0].loaderVersion) artifact $($target[0].artifactVersion)."
}

$assetCompletion = Join-Path $clientsRoot "assets\.complete-$Version"
if (-not (Test-Path -LiteralPath (Join-Path $baseClient 'classpath.txt') -PathType Leaf) -or
    ($IncludeAssets -and -not (Test-Path -LiteralPath $assetCompletion -PathType Leaf))) {
    & (Join-Path $PSScriptRoot 'setup-vanilla-client.ps1') `
        -Version $Version -IncludeAssets:$IncludeAssets
}

$normalizedProfile = Join-Path $client 'profile.json'
$classpathFile = Join-Path $client 'classpath.txt'
if ((Test-Path -LiteralPath $normalizedProfile -PathType Leaf) -and
    (Test-Path -LiteralPath $classpathFile -PathType Leaf)) {
    $existing = Get-Content -LiteralPath $normalizedProfile -Raw | ConvertFrom-Json
    $missingClasspath = @(Get-Content -LiteralPath $classpathFile | Where-Object {
        -not (Test-Path -LiteralPath $_ -PathType Leaf)
    })
    if ([int]$existing.setupRevision -eq 2 -and
        $existing.loader -eq $Loader -and $existing.minecraftVersion -eq $Version -and
        $existing.loaderVersion -eq $LoaderVersion -and $missingClasspath.Count -eq 0) {
        Write-Host "READY: isolated $Loader $Version client at $client"
        Write-Host "loader=$LoaderVersion mainClass=$($existing.mainClass) (cached)"
        return
    }
}

function Read-ResponseText($Response) {
    if ($Response.Content -is [byte[]]) {
        return [Text.Encoding]::UTF8.GetString($Response.Content).Trim()
    }
    return ([string]$Response.Content).Trim()
}

function Download-Verified([string] $Uri, [string] $Destination, [string] $ExpectedSha1) {
    $expected = $ExpectedSha1.Trim().ToUpperInvariant()
    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        if ((Get-FileHash -LiteralPath $Destination -Algorithm SHA1).Hash -eq $expected) { return }
        Remove-Item -LiteralPath $Destination -Force
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    $partial = "$Destination.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $partial
        if ((Get-FileHash -LiteralPath $partial -Algorithm SHA1).Hash -ne $expected) {
            throw "SHA-1 mismatch for $Destination"
        }
        Move-Item -LiteralPath $partial -Destination $Destination
    } finally {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    }
}

function Download-VerifiedAny(
    [string] $Uri,
    [string] $Destination,
    [string[]] $ExpectedSha1s) {
    $expected = @($ExpectedSha1s | Where-Object { $_ -match '^[0-9A-Fa-f]{40}$' } |
        ForEach-Object { $_.ToUpperInvariant() })
    if ($expected.Count -eq 0) { throw "No usable SHA-1 was published for $Uri" }
    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        if ($expected -contains (Get-FileHash -LiteralPath $Destination -Algorithm SHA1).Hash) { return }
        Remove-Item -LiteralPath $Destination -Force
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    $partial = "$Destination.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $partial
        $actual = (Get-FileHash -LiteralPath $partial -Algorithm SHA1).Hash
        if ($expected -notcontains $actual) { throw "SHA-1 mismatch for $Destination" }
        Move-Item -LiteralPath $partial -Destination $Destination
    } finally {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    }
}

function Read-ZipEntryText([string] $ArchivePath, [string] $EntryName) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($ArchivePath)
    try {
        $entry = $archive.GetEntry($EntryName)
        if ($null -eq $entry) { throw "$ArchivePath does not contain $EntryName" }
        $reader = [IO.StreamReader]::new($entry.Open(), [Text.Encoding]::UTF8)
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $archive.Dispose() }
}

function Expand-ZipEntry([string] $ArchivePath, [string] $EntryName, [string] $Destination) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    $archive = [IO.Compression.ZipFile]::OpenRead($ArchivePath)
    try {
        $entry = $archive.GetEntry($EntryName)
        if ($null -eq $entry) { throw "$ArchivePath does not contain $EntryName" }
        $input = $entry.Open()
        try {
            $output = [IO.File]::Open($Destination, [IO.FileMode]::Create,
                [IO.FileAccess]::Write, [IO.FileShare]::None)
            try { $input.CopyTo($output) } finally { $output.Dispose() }
        } finally { $input.Dispose() }
    } finally { $archive.Dispose() }
}

function Test-WindowsRules($Rules) {
    if ($null -eq $Rules -or @($Rules).Count -eq 0) { return $true }
    $allowed = $false
    foreach ($rule in @($Rules)) {
        $matches = $true
        if ($null -ne $rule.os) {
            if ($null -ne $rule.os.name -and $rule.os.name -ne 'windows') { $matches = $false }
            if ($matches -and $null -ne $rule.os.arch -and 'x86_64' -notmatch $rule.os.arch) {
                $matches = $false
            }
            if ($matches -and $null -ne $rule.os.version -and
                [Environment]::OSVersion.VersionString -notmatch $rule.os.version) {
                $matches = $false
            }
        }
        if ($null -ne $rule.features) { $matches = $false }
        if ($matches) { $allowed = $rule.action -eq 'allow' }
    }
    return $allowed
}

function Maven-Identity([string] $Coordinate) {
    $plain = $Coordinate.Split('@')[0]
    $parts = $plain.Split(':')
    if ($parts.Count -lt 3) { throw "Unsupported Maven coordinate: $Coordinate" }
    return "$($parts[0]):$($parts[1])"
}

function Maven-RelativePath([string] $Coordinate) {
    $coordinateParts = $Coordinate.Split('@', 2)
    $extension = if ($coordinateParts.Count -eq 2) { $coordinateParts[1] } else { 'jar' }
    $parts = $coordinateParts[0].Split(':')
    if ($parts.Count -lt 3 -or $parts.Count -gt 4) {
        throw "Unsupported Maven coordinate: $Coordinate"
    }
    $classifier = if ($parts.Count -eq 4) { "-$($parts[3])" } else { '' }
    return ($parts[0].Replace('.', '/') + "/$($parts[1])/$($parts[2])/" +
        "$($parts[1])-$($parts[2])$classifier.$extension")
}

function Library-RelativePath($Library) {
    if ($null -ne $Library.downloads -and $null -ne $Library.downloads.artifact -and
        -not [string]::IsNullOrWhiteSpace([string]$Library.downloads.artifact.path)) {
        return [string]$Library.downloads.artifact.path
    }
    return Maven-RelativePath ([string]$Library.name)
}

function Select-Arguments($Entries) {
    $selected = [Collections.Generic.List[string]]::new()
    foreach ($entry in @($Entries)) {
        if ($entry -is [string]) {
            $selected.Add([string]$entry)
        } elseif ($null -ne $entry -and (Test-WindowsRules $entry.rules)) {
            foreach ($value in @($entry.value)) { $selected.Add([string]$value) }
        }
    }
    return @($selected)
}

function Split-LegacyArguments([string] $Value) {
    $tokens = [Collections.Generic.List[string]]::new()
    foreach ($match in [regex]::Matches($Value, '(?:"((?:\\.|[^"])*)"|(\S+))')) {
        if ($match.Groups[1].Success) { $tokens.Add($match.Groups[1].Value) }
        else { $tokens.Add($match.Groups[2].Value) }
    }
    return @($tokens)
}

New-Item -ItemType Directory -Force -Path $client, (Join-Path $client 'versions'),
    (Join-Path $client 'libraries'), (Join-Path $client 'hook-run\mods') | Out-Null
$baseVersionDirectory = Join-Path $client "versions\$Version"
New-Item -ItemType Directory -Force -Path $baseVersionDirectory | Out-Null
Copy-Item -LiteralPath (Join-Path $baseClient 'version.json') `
    -Destination (Join-Path $baseVersionDirectory "$Version.json") -Force
Copy-Item -LiteralPath (Join-Path $baseClient 'client.jar') `
    -Destination (Join-Path $baseVersionDirectory "$Version.jar") -Force
$launcherProfiles = Join-Path $client 'launcher_profiles.json'
if (-not (Test-Path -LiteralPath $launcherProfiles -PathType Leaf)) {
    [ordered]@{
        profiles = [ordered]@{}
        selectedProfile = $null
        clientToken = '00000000-0000-0000-0000-000000000001'
        authenticationDatabase = [ordered]@{}
        launcherVersion = [ordered]@{ name = 'mcREPL'; format = 21 }
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $launcherProfiles -Encoding UTF8
}

$downloads = Join-Path $projectRoot '.servers\downloads'
$legacyNeoCoordinate = $Loader -eq 'neoforge' -and $Version -eq '1.20.1'
$artifactName = if ($Loader -eq 'forge' -or $legacyNeoCoordinate) { 'forge' } else { 'neoforge' }
$installer = Join-Path $downloads "$artifactName-$ArtifactVersion-installer.jar"
$repository = if ($Loader -eq 'forge') {
    'https://maven.minecraftforge.net/net/minecraftforge/forge'
} elseif ($legacyNeoCoordinate) {
    'https://maven.neoforged.net/releases/net/neoforged/forge'
} else {
    'https://maven.neoforged.net/releases/net/neoforged/neoforge'
}
$uri = "$repository/$ArtifactVersion/$artifactName-$ArtifactVersion-installer.jar"
if (-not (Test-Path -LiteralPath $installer -PathType Leaf)) {
    $sha1 = Read-ResponseText (Invoke-WebRequest -UseBasicParsing -Uri "$uri.sha1")
    if ($sha1 -notmatch '^[0-9A-Fa-f]{40}$') { throw "Invalid SHA-1 response for $uri" }
    Download-Verified $uri $installer $sha1
}

$manualLegacyClient = $Loader -eq 'forge' -and $Version -eq '1.7.10'
if ($manualLegacyClient) {
    # This SimpleInstaller generation exposes only GUI client installation. Its signed/verified
    # installer already contains the complete launcher profile and universal Forge JAR, so install
    # those deterministically and fetch the profile's checksum-pinned Maven dependencies ourselves.
    $installProfile = Read-ZipEntryText $installer 'install_profile.json' | ConvertFrom-Json
    $legacyProfile = $installProfile.versionInfo
    $legacyProfileId = [string]$legacyProfile.id
    $legacyProfileDirectory = Join-Path $client "versions\$legacyProfileId"
    New-Item -ItemType Directory -Force -Path $legacyProfileDirectory | Out-Null
    $legacyProfile | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath `
        (Join-Path $legacyProfileDirectory "$legacyProfileId.json") -Encoding UTF8

    $embeddedName = [string]$installProfile.install.filePath
    $forgeLibrary = Join-Path (Join-Path $client 'libraries') `
        ((Maven-RelativePath ([string]$installProfile.install.path)) -replace '/',
            [IO.Path]::DirectorySeparatorChar)
    Expand-ZipEntry $installer $embeddedName $forgeLibrary

    foreach ($library in @($legacyProfile.libraries)) {
        if ([string]$library.name -eq [string]$installProfile.install.path) { continue }
        $relative = Maven-RelativePath ([string]$library.name)
        $destination = Join-Path (Join-Path $client 'libraries') `
            ($relative -replace '/', [IO.Path]::DirectorySeparatorChar)
        $base = if ([string]::IsNullOrWhiteSpace([string]$library.url)) {
            'https://libraries.minecraft.net/'
        } else { ([string]$library.url).TrimEnd('/') + '/' }
        $libraryUri = $base + $relative
        $checksums = @($library.checksums)
        try {
            $remoteSha1 = Read-ResponseText `
                (Invoke-WebRequest -UseBasicParsing -Uri "$libraryUri.sha1")
            if ($remoteSha1 -match '^[0-9A-Fa-f]{40}$') { $checksums = @($remoteSha1) }
        } catch {
            if ($checksums.Count -eq 0) { throw }
        }
        Download-VerifiedAny $libraryUri $destination $checksums
    }
} else {
    Push-Location $client
    try {
        & $InstallerJava -jar $installer --installClient $client
        if ($LASTEXITCODE -ne 0) { throw "$Loader $ArtifactVersion installer exited $LASTEXITCODE" }
    } finally {
        Pop-Location
    }
}

$candidateProfiles = @(Get-ChildItem -LiteralPath (Join-Path $client 'versions') -Filter '*.json' `
    -Recurse -File | Where-Object { $_.Directory.Name -ne $Version } | ForEach-Object {
        try {
            $metadata = Get-Content -LiteralPath $_.FullName -Raw | ConvertFrom-Json
            if ($metadata.inheritsFrom -eq $Version -and -not [string]::IsNullOrWhiteSpace($metadata.mainClass)) {
                [pscustomobject]@{ File = $_.FullName; Metadata = $metadata }
            }
        } catch {}
    })
$profileCandidate = @($candidateProfiles | Where-Object {
    $_.File -like "*$LoaderVersion*"
}) | Select-Object -First 1
if ($null -eq $profileCandidate -and $candidateProfiles.Count -eq 1) {
    $profileCandidate = $candidateProfiles[0]
}
if ($null -eq $profileCandidate) {
    throw "Could not identify the installed $Loader $LoaderVersion client profile under $client."
}
$profileMetadata = $profileCandidate.Metadata

$profileLibraries = [Collections.Generic.List[string]]::new()
$profileKeys = @{}
foreach ($library in @($profileMetadata.libraries)) {
    if (-not (Test-WindowsRules $library.rules)) { continue }
    $relative = Library-RelativePath $library
    if (-not $relative.EndsWith('.jar', [StringComparison]::OrdinalIgnoreCase)) { continue }
    $path = Join-Path (Join-Path $client 'libraries') `
        ($relative -replace '/', [IO.Path]::DirectorySeparatorChar)
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Installed $Loader profile library is missing: $path"
    }
    $profileLibraries.Add([IO.Path]::GetFullPath($path))
    $profileKeys[(Maven-Identity ([string]$library.name))] = $true
}

$baseMetadata = Get-Content -LiteralPath (Join-Path $baseClient 'version.json') -Raw | ConvertFrom-Json
$baseKeysByPath = @{}
foreach ($library in @($baseMetadata.libraries)) {
    if (-not (Test-WindowsRules $library.rules) -or $null -eq $library.downloads.artifact) { continue }
    $path = Join-Path (Join-Path $baseClient 'libraries') `
        (([string]$library.downloads.artifact.path) -replace '/', [IO.Path]::DirectorySeparatorChar)
    $baseKeysByPath[[IO.Path]::GetFullPath($path).ToLowerInvariant()] =
        Maven-Identity ([string]$library.name)
}
$baseLibraries = foreach ($path in Get-Content -LiteralPath (Join-Path $baseClient 'classpath.txt')) {
    $full = [IO.Path]::GetFullPath($path)
    if ($full -eq [IO.Path]::GetFullPath((Join-Path $baseClient 'client.jar'))) { continue }
    $key = $baseKeysByPath[$full.ToLowerInvariant()]
    if ($null -ne $key -and $profileKeys.ContainsKey($key)) { continue }
    $full
}
$classpath = @($profileLibraries) + @($baseLibraries) +
    @((Join-Path $baseVersionDirectory "$Version.jar"))
$seen = @{}
$classpath = @($classpath | Where-Object {
    $key = ([IO.Path]::GetFullPath($_)).ToLowerInvariant()
    if ($seen.ContainsKey($key)) { return $false }
    $seen[$key] = $true
    return $true
})
$classpath | Set-Content -LiteralPath $classpathFile -Encoding UTF8

$legacyArguments = [string]$profileMetadata.minecraftArguments
$gameArgumentsComplete = -not [string]::IsNullOrWhiteSpace($legacyArguments)
$gameArguments = if ($gameArgumentsComplete) {
    Split-LegacyArguments $legacyArguments
} else {
    Select-Arguments $profileMetadata.arguments.game
}
$jvmArguments = Select-Arguments $profileMetadata.arguments.jvm
[ordered]@{
    schema = 1
    setupRevision = 2
    loader = $Loader
    minecraftVersion = $Version
    loaderVersion = $LoaderVersion
    artifactVersion = $ArtifactVersion
    profileId = [IO.Path]::GetFileNameWithoutExtension($profileCandidate.File)
    inheritsFrom = [string]$profileMetadata.inheritsFrom
    mainClass = [string]$profileMetadata.mainClass
    gameArgumentsComplete = $gameArgumentsComplete
    gameArguments = @($gameArguments)
    jvmArguments = @($jvmArguments)
} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $normalizedProfile -Encoding UTF8
[IO.Path]::GetFullPath($baseClient) |
    Set-Content -LiteralPath (Join-Path $client 'base-client.txt') -Encoding UTF8

Write-Host "READY: isolated $Loader $Version client at $client"
Write-Host "loader=$LoaderVersion mainClass=$($profileMetadata.mainClass) loaderLibraries=$($profileLibraries.Count)"
