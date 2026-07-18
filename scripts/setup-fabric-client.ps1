[CmdletBinding()]
param(
    [string] $Version = '1.21.4',
    [string] $LoaderVersion,
    [ValidateSet('fabric', 'legacy-fabric')]
    [string] $Loader = 'fabric',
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

if ([string]::IsNullOrWhiteSpace($LoaderVersion)) {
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
    $LoaderVersion = [string]$target[0].loaderVersion
}

$baseSetup = Join-Path $PSScriptRoot 'setup-vanilla-client.ps1'
$assetCompletion = Join-Path $clientsRoot "assets\.complete-$Version"
if (-not (Test-Path -LiteralPath (Join-Path $baseClient 'classpath.txt') -PathType Leaf) -or
    ($IncludeAssets -and -not (Test-Path -LiteralPath $assetCompletion -PathType Leaf))) {
    & $baseSetup -Version $Version -IncludeAssets:$IncludeAssets
}

$libraries = Join-Path $client 'libraries'
New-Item -ItemType Directory -Force -Path $client, $libraries, (Join-Path $client 'run'),
    (Join-Path $client 'run\mods') | Out-Null

function Resolve-MavenArtifact([string] $Coordinate, [string] $Repository) {
    $parts = $Coordinate.Split(':')
    if ($parts.Count -ne 3) { throw "Unsupported Maven coordinate: $Coordinate" }
    $groupPath = $parts[0].Replace('.', '/')
    $relative = "$groupPath/$($parts[1])/$($parts[2])/$($parts[1])-$($parts[2]).jar"
    return [pscustomobject]@{
        Relative = $relative
        Uri = $Repository.TrimEnd('/') + '/' + $relative
    }
}

function Read-ResponseText($Response) {
    if ($Response.Content -is [byte[]]) {
        return [Text.Encoding]::UTF8.GetString($Response.Content).Trim()
    }
    return ([string]$Response.Content).Trim()
}

function Download-Verified(
    [string] $Uri,
    [string] $Destination,
    [string] $ExpectedHash,
    [ValidateSet('SHA1', 'SHA256')] [string] $Algorithm = 'SHA256') {
    $expected = $ExpectedHash.Trim().ToUpperInvariant()
    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        if ((Get-FileHash -Algorithm $Algorithm -LiteralPath $Destination).Hash -eq $expected) { return }
        Remove-Item -LiteralPath $Destination -Force
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    $partial = "$Destination.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading $Uri"
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $partial
        if ((Get-FileHash -Algorithm $Algorithm -LiteralPath $partial).Hash -ne $expected) {
            throw "$Algorithm mismatch for $Destination"
        }
        Move-Item -LiteralPath $partial -Destination $Destination
    }
    finally {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    }
}

$loaderClasspath = [Collections.Generic.List[string]]::new()
$profile = if ($Loader -eq 'fabric') {
    $fabricProfile = Invoke-RestMethod -Uri `
        "https://meta.fabricmc.net/v2/versions/loader/$Version/$LoaderVersion/profile/json"
    if ($fabricProfile.inheritsFrom -ne $Version -or
        $fabricProfile.mainClass -notmatch '^net\.fabricmc\.loader\.(impl\.)?launch\.knot\.KnotClient$') {
        throw "Unexpected Fabric client profile: $($fabricProfile | ConvertTo-Json -Depth 6 -Compress)"
    }
    foreach ($library in @($fabricProfile.libraries)) {
        $artifact = Resolve-MavenArtifact ([string]$library.name) ([string]$library.url)
        $destination = Join-Path $libraries `
            ($artifact.Relative -replace '/', [IO.Path]::DirectorySeparatorChar)
        $sha256 = [string]$library.sha256
        if ([string]::IsNullOrWhiteSpace($sha256)) {
            $sha256 = Read-ResponseText `
                (Invoke-WebRequest -UseBasicParsing -Uri ($artifact.Uri + '.sha256'))
        }
        if ($sha256 -notmatch '^[0-9a-fA-F]{64}$') {
            throw "Invalid SHA-256 sidecar for $($library.name): $sha256"
        }
        Download-Verified $artifact.Uri $destination $sha256
        $loaderClasspath.Add($destination)
    }
    $fabricProfile
} else {
    $legacy = Invoke-RestMethod -Uri `
        "https://meta.legacyfabric.net/v2/versions/loader/$Version/$LoaderVersion"
    $mainClass = [string]$legacy.launcherMeta.mainClass.client
    if ($mainClass -notmatch '^net\.fabricmc\.loader\.(impl\.)?launch\.knot\.KnotClient$') {
        throw "Unexpected Legacy Fabric client main class: $mainClass"
    }
    foreach ($library in @($legacy.launcherMeta.libraries.common)) {
        $artifact = Resolve-MavenArtifact ([string]$library.name) ([string]$library.url)
        $destination = Join-Path $libraries `
            ($artifact.Relative -replace '/', [IO.Path]::DirectorySeparatorChar)
        Download-Verified $artifact.Uri $destination ([string]$library.sha1) SHA1
        $loaderClasspath.Add($destination)
    }
    foreach ($coordinate in @($legacy.intermediary.maven, $legacy.loader.maven)) {
        $repository = if ($coordinate.StartsWith('net.legacyfabric:')) {
            'https://maven.legacyfabric.net/'
        } else { 'https://maven.fabricmc.net/' }
        $artifact = Resolve-MavenArtifact ([string]$coordinate) $repository
        $destination = Join-Path $libraries `
            ($artifact.Relative -replace '/', [IO.Path]::DirectorySeparatorChar)
        $sha1 = Read-ResponseText `
            (Invoke-WebRequest -UseBasicParsing -Uri ($artifact.Uri + '.sha1'))
        if ($sha1 -notmatch '^[0-9a-fA-F]{40}$') {
            throw "Invalid SHA-1 sidecar for ${coordinate}: $sha1"
        }
        Download-Verified $artifact.Uri $destination $sha1 SHA1
        $loaderClasspath.Add($destination)
    }
    [pscustomobject][ordered]@{
        inheritsFrom = $Version
        mainClass = $mainClass
        loaderVersion = $LoaderVersion
        loader = 'legacy-fabric'
    }
}

$baseClasspath = Get-Content -LiteralPath (Join-Path $baseClient 'classpath.txt')
# Knot owns ASM. Old official profiles may carry asm-all while newer ones carry individual ASM
# modules; retaining either alongside the Loader-owned generation can fail before Knot starts.
$baseClasspath = @($baseClasspath | Where-Object {
    $_ -notmatch '[\\/]org[\\/]ow2[\\/]asm[\\/]asm(?:-[^\\/]+)?[\\/]'
})
@($loaderClasspath) + $baseClasspath |
    Set-Content -LiteralPath (Join-Path $client 'classpath.txt') -Encoding UTF8
$profile | ConvertTo-Json -Depth 8 |
    Set-Content -LiteralPath (Join-Path $client 'profile.json') -Encoding UTF8
[IO.Path]::GetFullPath($baseClient) |
    Set-Content -LiteralPath (Join-Path $client 'base-client.txt') -Encoding UTF8

Write-Host "READY: isolated $Loader $Version client at $client"
Write-Host "loader=$LoaderVersion mainClass=$($profile.mainClass) loaderLibraries=$($loaderClasspath.Count)"
