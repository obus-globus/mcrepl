[CmdletBinding()]
param(
    [ValidateSet('1.21.4')]
    [string] $Version = '1.21.4',
    [string] $LoaderVersion = '0.17.2',
    [switch] $IncludeAssets
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$clientsRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot '.clients'))
$baseClient = [IO.Path]::GetFullPath((Join-Path $clientsRoot "vanilla-$Version"))
$client = [IO.Path]::GetFullPath((Join-Path $clientsRoot "fabric-$Version"))
if (-not $client.StartsWith($clientsRoot + [IO.Path]::DirectorySeparatorChar,
    [StringComparison]::OrdinalIgnoreCase)) {
    throw "Client directory escapes the isolated client root: $client"
}

$baseSetup = Join-Path $PSScriptRoot 'setup-vanilla-client.ps1'
if (-not (Test-Path -LiteralPath (Join-Path $baseClient 'classpath.txt') -PathType Leaf) -or
    ($IncludeAssets -and -not (Test-Path -LiteralPath (Join-Path $baseClient 'assets\objects') -PathType Container))) {
    & $baseSetup -Version $Version -IncludeAssets:$IncludeAssets
    if ($LASTEXITCODE -ne 0) { throw "Vanilla client setup exited $LASTEXITCODE" }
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

function Download-Verified([string] $Uri, [string] $Destination, [string] $ExpectedSha256) {
    $expected = $ExpectedSha256.Trim().ToUpperInvariant()
    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        if ((Get-FileHash -Algorithm SHA256 -LiteralPath $Destination).Hash -eq $expected) { return }
        Remove-Item -LiteralPath $Destination -Force
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    $partial = "$Destination.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading $Uri"
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $partial
        if ((Get-FileHash -Algorithm SHA256 -LiteralPath $partial).Hash -ne $expected) {
            throw "SHA-256 mismatch for $Destination"
        }
        Move-Item -LiteralPath $partial -Destination $Destination
    }
    finally {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    }
}

$profileUri = "https://meta.fabricmc.net/v2/versions/loader/$Version/$LoaderVersion/profile/json"
$profile = Invoke-RestMethod -Uri $profileUri
if ($profile.inheritsFrom -ne $Version -or $profile.mainClass -ne 'net.fabricmc.loader.impl.launch.knot.KnotClient') {
    throw "Unexpected Fabric client profile: $($profile | ConvertTo-Json -Depth 6 -Compress)"
}

$loaderClasspath = [Collections.Generic.List[string]]::new()
foreach ($library in @($profile.libraries)) {
    $artifact = Resolve-MavenArtifact ([string]$library.name) ([string]$library.url)
    $destination = Join-Path $libraries ($artifact.Relative -replace '/', [IO.Path]::DirectorySeparatorChar)
    $sha256 = [string]$library.sha256
    if ([string]::IsNullOrWhiteSpace($sha256)) {
        $sha256 = Read-ResponseText (Invoke-WebRequest -UseBasicParsing -Uri ($artifact.Uri + '.sha256'))
    }
    if ($sha256 -notmatch '^[0-9a-fA-F]{64}$') {
        throw "Invalid SHA-256 sidecar for $($library.name): $sha256"
    }
    Download-Verified $artifact.Uri $destination $sha256
    $loaderClasspath.Add($destination)
}

$baseClasspath = Get-Content -LiteralPath (Join-Path $baseClient 'classpath.txt')
# Fabric's profile owns ASM. The official launcher profile also carries an older ASM core JAR;
# retaining both is rejected by Fabric Loader before Knot starts.
$baseClasspath = @($baseClasspath | Where-Object {
    $_ -notmatch '[\\/]org[\\/]ow2[\\/]asm[\\/]asm[\\/]'
})
@($loaderClasspath) + $baseClasspath |
    Set-Content -LiteralPath (Join-Path $client 'classpath.txt') -Encoding UTF8
$profile | ConvertTo-Json -Depth 8 |
    Set-Content -LiteralPath (Join-Path $client 'profile.json') -Encoding UTF8
[IO.Path]::GetFullPath($baseClient) |
    Set-Content -LiteralPath (Join-Path $client 'base-client.txt') -Encoding UTF8

Write-Host "READY: isolated Fabric $Version client at $client"
Write-Host "loader=$LoaderVersion mainClass=$($profile.mainClass) loaderLibraries=$($loaderClasspath.Count)"
