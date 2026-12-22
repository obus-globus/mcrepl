[CmdletBinding()]
param(
    [string] $Version = '26.4.1',
    [switch] $IncludeAssets
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$clientsRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot '.clients'))
$client = [IO.Path]::GetFullPath((Join-Path $clientsRoot "vanilla-$Version"))
if (-not $client.StartsWith($clientsRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Client directory escapes the isolated client root: $client"
}
$downloads = Join-Path $clientsRoot 'downloads'
$libraries = Join-Path $client 'libraries'
$natives = Join-Path $client 'natives'
$assets = Join-Path $clientsRoot 'assets'
New-Item -ItemType Directory -Force -Path $client, $downloads, $libraries, $natives, $assets,
    (Join-Path $natives 'java'), (Join-Path $natives 'jna'), (Join-Path $natives 'lwjgl'),
    (Join-Path $natives 'netty') | Out-Null

function Download-Verified([string] $Uri, [string] $Destination, [string] $ExpectedSha1) {
    $expected = $ExpectedSha1.Trim().ToUpperInvariant()
    $cacheDirectory = Join-Path (Join-Path $downloads 'sha1') $expected.Substring(0, 2).ToLowerInvariant()
    $cached = Join-Path $cacheDirectory $expected.ToLowerInvariant()
    $verified = "$cached.verified"

    function Record-Verified([string] $Path, [string] $Marker) {
        $file = Get-Item -LiteralPath $Path
        Set-Content -LiteralPath $Marker `
            -Value "$($file.Length) $($file.LastWriteTimeUtc.Ticks)" -Encoding ASCII
    }

    function Test-Verified([string] $Path, [string] $Marker, [string] $Expected) {
        if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $false }
        $file = Get-Item -LiteralPath $Path
        $fingerprint = "$($file.Length) $($file.LastWriteTimeUtc.Ticks)"
        if ((Test-Path -LiteralPath $Marker -PathType Leaf) -and
            ((Get-Content -LiteralPath $Marker -Raw).Trim() -eq $fingerprint)) { return $true }
        if ((Get-FileHash -Algorithm SHA1 -LiteralPath $Path).Hash -ne $Expected) { return $false }
        Set-Content -LiteralPath $Marker -Value $fingerprint -Encoding ASCII
        return $true
    }

    function Link-Or-Copy([string] $Source, [string] $Target) {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Target) | Out-Null
        try { New-Item -ItemType HardLink -Path $Target -Target $Source -ErrorAction Stop | Out-Null }
        catch { Copy-Item -LiteralPath $Source -Destination $Target }
    }

    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        if ((Get-FileHash -Algorithm SHA1 -LiteralPath $Destination).Hash -eq $expected) {
            if (-not (Test-Path -LiteralPath $cached -PathType Leaf)) {
                New-Item -ItemType Directory -Force -Path $cacheDirectory | Out-Null
                Link-Or-Copy $Destination $cached
                Record-Verified $cached $verified
            }
            return
        }
        Remove-Item -LiteralPath $Destination -Force
    }
    New-Item -ItemType Directory -Force -Path $cacheDirectory | Out-Null
    if (Test-Verified $cached $verified $expected) {
        Link-Or-Copy $cached $Destination
        return
    }
    Remove-Item -LiteralPath $cached, $verified -Force -ErrorAction SilentlyContinue
    $partial = "$cached.$PID.part"
    Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
    Write-Host "Downloading $Uri"
    Invoke-WebRequest -Uri $Uri -OutFile $partial
    if ((Get-FileHash -Algorithm SHA1 -LiteralPath $partial).Hash -ne $expected) {
        Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
        throw "SHA-1 mismatch for $Destination"
    }
    Move-Item -LiteralPath $partial -Destination $cached
    Record-Verified $cached $verified
    Link-Or-Copy $cached $Destination
}

function Test-WindowsRules($Rules) {
    if ($null -eq $Rules -or @($Rules).Count -eq 0) { return $true }
    $allowed = $false
    foreach ($rule in @($Rules)) {
        $matches = $true
        if ($null -ne $rule.os) {
            if ($null -ne $rule.os.name -and $rule.os.name -ne 'windows') { $matches = $false }
            if ($matches -and $null -ne $rule.os.arch -and 'x86_64' -notmatch $rule.os.arch) { $matches = $false }
            if ($matches -and $null -ne $rule.os.version -and [Environment]::OSVersion.VersionString -notmatch $rule.os.version) {
                $matches = $false
            }
        }
        if ($null -ne $rule.features) { $matches = $false }
        if ($matches) { $allowed = $rule.action -eq 'allow' }
    }
    return $allowed
}

function Expand-NativeArchive([string] $Archive, [string] $DestinationRoot) {
    $root = [IO.Path]::GetFullPath($DestinationRoot).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $zip = [IO.Compression.ZipFile]::OpenRead($Archive)
    try {
        foreach ($entry in $zip.Entries) {
            if ([string]::IsNullOrEmpty($entry.Name) -or $entry.FullName.StartsWith('META-INF/')) { continue }
            $destination = [IO.Path]::GetFullPath((Join-Path $root $entry.FullName))
            if (-not $destination.StartsWith($root + [IO.Path]::DirectorySeparatorChar,
                [StringComparison]::OrdinalIgnoreCase)) {
                throw "Native archive entry escapes destination: $($entry.FullName)"
            }
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destination) | Out-Null
            $input = $entry.Open()
            $output = [IO.File]::Create($destination)
            try { $input.CopyTo($output) }
            finally { $output.Dispose(); $input.Dispose() }
        }
    }
    finally { $zip.Dispose() }
}

$manifest = Invoke-RestMethod -Uri 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
$entry = $manifest.versions | Where-Object id -eq $Version | Select-Object -First 1
if ($null -eq $entry) { throw "Minecraft $Version is absent from the official version manifest." }
$versionFile = Join-Path $client 'version.json'
Download-Verified $entry.url $versionFile $entry.sha1
$metadata = Get-Content -LiteralPath $versionFile -Raw | ConvertFrom-Json
Download-Verified $metadata.downloads.client.url (Join-Path $client 'client.jar') $metadata.downloads.client.sha1

$classpath = [Collections.Generic.List[string]]::new()
$classpath.Add((Join-Path $client 'client.jar'))
$nativeArchives = [Collections.Generic.List[string]]::new()
foreach ($library in @($metadata.libraries)) {
    if (-not (Test-WindowsRules $library.rules)) { continue }
    if ($null -ne $library.downloads.artifact) {
        $artifact = $library.downloads.artifact
        $destination = Join-Path $libraries ($artifact.path -replace '/', [IO.Path]::DirectorySeparatorChar)
        Download-Verified $artifact.url $destination $artifact.sha1
        $classpath.Add($destination)
    }
    if ($null -ne $library.natives -and $null -ne $library.natives.windows) {
        $classifier = ([string]$library.natives.windows).Replace('${arch}', '64')
        $classifierProperty = $library.downloads.classifiers.PSObject.Properties[$classifier]
        if ($null -eq $classifierProperty) { continue }
        $native = $classifierProperty.Value
        $destination = Join-Path $libraries ($native.path -replace '/', [IO.Path]::DirectorySeparatorChar)
        Download-Verified $native.url $destination $native.sha1
        $nativeArchives.Add($destination)
    }
}

foreach ($archive in $nativeArchives) {
    Expand-NativeArchive $archive $natives
}

$assetIndexFile = Join-Path (Join-Path $assets 'indexes') "$($metadata.assetIndex.id).json"
Download-Verified $metadata.assetIndex.url $assetIndexFile $metadata.assetIndex.sha1
if ($IncludeAssets) {
    $assetIndex = Get-Content -LiteralPath $assetIndexFile -Raw | ConvertFrom-Json
    $assetDownloads = @(foreach ($property in $assetIndex.objects.PSObject.Properties) {
        $hash = [string]$property.Value.hash
        $prefix = $hash.Substring(0, 2)
        [pscustomobject]@{
            Hash = $hash
            Uri = "https://resources.download.minecraft.net/$prefix/$hash"
            Destination = Join-Path (Join-Path (Join-Path $assets 'objects') $prefix) $hash
            Verified = Join-Path (Join-Path (Join-Path $assets 'verified-sha1') $prefix) $hash
        }
    }) | Sort-Object Hash -Unique
    Write-Host "Downloading/verifying $($assetDownloads.Count) asset objects with 24 workers"
    $objectDirectories = @($assetDownloads | ForEach-Object {
        Split-Path -Parent $_.Destination
    } | Sort-Object -Unique)
    $verifiedDirectories = @($assetDownloads | ForEach-Object {
        Split-Path -Parent $_.Verified
    } | Sort-Object -Unique)
    New-Item -ItemType Directory -Force -Path ($objectDirectories + $verifiedDirectories) | Out-Null
    $assetDownloads | ForEach-Object -Parallel {
        $ErrorActionPreference = 'Stop'
        $expected = $_.Hash.ToUpperInvariant()
        $destination = $_.Destination
        $verified = $_.Verified
        if (Test-Path -LiteralPath $destination -PathType Leaf) {
            $file = Get-Item -LiteralPath $destination
            $fingerprint = "$($file.Length) $($file.LastWriteTimeUtc.Ticks)"
            if ((Test-Path -LiteralPath $verified -PathType Leaf) -and
                ((Get-Content -LiteralPath $verified -Raw).Trim() -eq $fingerprint)) { return }
            if ((Get-FileHash -Algorithm SHA1 -LiteralPath $destination).Hash -eq $expected) {
                Set-Content -LiteralPath $verified -Value $fingerprint -Encoding ASCII
                return
            }
            Remove-Item -LiteralPath $destination -Force
            Remove-Item -LiteralPath $verified -Force -ErrorAction SilentlyContinue
        }
        $partial = "$destination.$PID.part"
        try {
            Invoke-WebRequest -Uri $_.Uri -OutFile $partial
            if ((Get-FileHash -Algorithm SHA1 -LiteralPath $partial).Hash -ne $expected) {
                throw "SHA-1 mismatch for $destination"
            }
            Move-Item -LiteralPath $partial -Destination $destination
            $file = Get-Item -LiteralPath $destination
            Set-Content -LiteralPath $verified `
                -Value "$($file.Length) $($file.LastWriteTimeUtc.Ticks)" -Encoding ASCII
        }
        finally {
            Remove-Item -LiteralPath $partial -Force -ErrorAction SilentlyContinue
        }
    } -ThrottleLimit 24
    Set-Content -LiteralPath (Join-Path $assets ".complete-$Version") `
        -Value ([DateTime]::UtcNow.ToString('o')) -Encoding ASCII
}

if ($null -ne $metadata.logging -and $null -ne $metadata.logging.client) {
    $logging = $metadata.logging.client.file
    Download-Verified $logging.url (Join-Path $client $logging.id) $logging.sha1
}

$classpath | Set-Content -LiteralPath (Join-Path $client 'classpath.txt') -Encoding UTF8
$assets | Set-Content -LiteralPath (Join-Path $client 'assets-path.txt') -Encoding UTF8
Write-Host "READY: isolated Vanilla $Version client at $client"
Write-Host "mainClass=$($metadata.mainClass) libraries=$($classpath.Count) natives=$($nativeArchives.Count) assets=$IncludeAssets"
