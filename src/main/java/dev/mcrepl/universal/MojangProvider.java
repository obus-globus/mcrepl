package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;

/** Official Mojang metadata/mappings provider for exact Vanilla distributions. */
final class MojangProvider {
    private static final URL VERSION_MANIFEST;
    private static final String ENGINE_VERSION = "mojang-proguard-asm-4";
    private static final Map<String, GameArtifacts> EXTRACTED_SERVERS =
        new java.util.concurrent.ConcurrentHashMap<String, GameArtifacts>();

    static {
        try {
            VERSION_MANIFEST = new URL(
                "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        } catch (Exception impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private MojangProvider() {}

    static Map<String, Object> catalogSummary() {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "vanilla");
        row.put("provider", "mojang");
        row.put("versionPolicy", "exact-official-metadata");
        row.put("stableReleaseFrom", "1.14.4");
        row.put("sourceNamespace", "mojmap");
        row.put("obfuscatedAvailability", "side mapping artifact required");
        row.put("namedIdentityFrom", "26.1");
        row.put("dedicatedServerLiveCertified", java.util.Arrays.asList(
            "1.14.4", "1.16.5", "1.17.1", "1.20.1", "1.21.4", "26.2"));
        row.put("clientLiveCertified", java.util.Arrays.asList("1.20.1", "1.21.4", "26.2"));
        row.put("integratedServerLiveCertified", java.util.Arrays.asList(
            "1.20.1", "1.21.4", "26.2"));
        return row;
    }

    static Map<String, Object> inspectVersion(
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        VersionMetadata metadata = resolveVersion(version, cache, offline, refresh);
        Map<String, Object> downloads = object(
            metadata.versionJson.get("downloads"), "version downloads");
        boolean named = isNamedRelease(version);
        boolean client = downloads.get("client") instanceof Map
            && (named || downloads.get("client_mappings") instanceof Map);
        boolean server = downloads.get("server") instanceof Map
            && (named || downloads.get("server_mappings") instanceof Map);
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "vanilla");
        row.put("provider", "mojang");
        row.put("minecraftVersion", version);
        row.put("sourceNamespace", "mojmap");
        row.put("mappingFormat", named ? "identity" : "mojang-proguard");
        row.put("clientResolvable", Boolean.valueOf(client));
        row.put("dedicatedServerResolvable", Boolean.valueOf(server));
        row.put("clientRuntimeNamespace", runtimeNamespace(version, "client"));
        row.put("dedicatedServerRuntimeNamespace", runtimeNamespace(version, "dedicated-server"));
        row.put("manifestSha256", metadata.manifest.sha256);
        row.put("versionMetadataSha256", metadata.versionMetadata.sha256);
        row.put("dedicatedServerLiveCertified", Boolean.valueOf(
            java.util.Arrays.asList("1.14.4", "1.16.5", "1.17.1", "1.20.1", "1.21.4", "26.2")
                .contains(version)));
        row.put("clientLiveCertified", Boolean.valueOf(
            java.util.Arrays.asList("1.20.1", "1.21.4", "26.2").contains(version)));
        return row;
    }

    static Resolution resolve(
        Map<String, Object> targetInfo,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        String loader = string(target.get("loader"));
        String side = string(target.get("distributionSide"));
        if (!"vanilla".equals(loader)) {
            throw new IllegalArgumentException(
                "the Mojang provider supports vanilla targets only; detected loader=" + loader);
        }
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Mojang provider requires a client or dedicated-server distribution; detected side=" + side);
        }

        String detectedVersion = string(target.get("minecraftVersion"));
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        String expectedNamespace = runtimeNamespace(version, side);
        if (runtimeNamespace != null && !runtimeNamespace.equals(expectedNamespace)) {
            throw new IllegalArgumentException(
                "target runtime namespace is " + runtimeNamespace
                    + "; expected " + expectedNamespace);
        }

        return resolveOfficial(version, side, target, cache, offline, refresh, verbose);
    }

    static Resolution resolveOfficial(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException("unsupported official distribution side: " + side);
        }
        return resolveOfficial(version, side, null, cache, offline, refresh, verbose);
    }

    private static Resolution resolveOfficial(
        String version,
        String side,
        Map<String, Object> target,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String expectedNamespace = runtimeNamespace(version, side);

        VersionMetadata metadata = resolveVersion(version, cache, offline, refresh);
        Map<String, Object> downloads = object(
            metadata.versionJson.get("downloads"), "version downloads");
        String downloadName = "client".equals(side) ? "client" : "server";
        String mappingsName = downloadName + "_mappings";
        boolean identityMappings = "mojmap".equals(expectedNamespace);
        Object mappingsDownload = downloads.get(mappingsName);
        if (!identityMappings && !(mappingsDownload instanceof Map)) {
            throw new IllegalArgumentException(
                "official Mojmap " + side + " mappings are unavailable for exact Minecraft "
                    + version + "; use a curated MCP profile where one exists");
        }
        Distribution official = resolveDistribution(
            version, side, metadata, cache, offline, refresh);
        ArtifactCache.Resolved distribution = official.distribution;
        ArtifactCache.Resolved mappingsArtifact = identityMappings ? null : download(
            cache, downloadName + "-mappings/" + version,
            object(mappingsDownload, downloadName + " mappings download"),
            offline, refresh, ArtifactCache.MAX_METADATA_BYTES);

        String gameHash = ArtifactCache.sha256(official.gameJar);
        String identityProof = target == null
            ? "official-artifacts-for-authoritative-loader-target"
            : verifyTargetArtifact(target, version, side, distribution.sha256, gameHash);

        NameMappings mappings = identityMappings
            ? NameMappings.identity() : NameMappings.parseMojang(mappingsArtifact.file.toPath());
        if (!identityMappings && (mappings.classCount() == 0 || mappings.methodCount() == 0)) {
            throw new IOException("Mojang mappings contain no classes or methods for " + version);
        }
        File namedJar;
        if (identityMappings) {
            namedJar = official.gameJar;
        } else {
            String preparedKey = ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
                + gameHash + '\n' + mappingsArtifact.sha256;
            namedJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
                @Override
                public void build(File output) throws Exception {
                    if (verbose) {
                        System.err.println("[mcrepl] generating Mojmap " + side
                            + " compile JAR for " + version);
                    }
                    remapJar(official.gameJar, output,
                        mappings.obfuscatedToNamed(ClassHierarchy.fromJar(official.gameJar)));
                }
            });
        }
        validateJar(namedJar);

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(namedJar);
        compileClasspath.addAll(official.libraries);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mojang");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("sourceNamespace", "mojmap");
        report.put("runtimeNamespace", expectedNamespace);
        report.put("identityProof", identityProof);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", distribution.sha256);
        if ("dedicated-server".equals(side)) report.put("outerServerSha256", distribution.sha256);
        report.put("gameJarSha256", gameHash);
        report.put("mappingFormat", identityMappings ? "identity" : "mojang-proguard");
        if (mappingsArtifact != null) report.put("mappingsSha256", mappingsArtifact.sha256);
        report.put("mappingClasses", Integer.valueOf(mappings.classCount()));
        report.put("mappingFields", Integer.valueOf(mappings.fieldCount()));
        report.put("mappingMethods", Integer.valueOf(mappings.methodCount()));
        report.put("compileJar", namedJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(namedJar));
        report.put("libraryCount", Integer.valueOf(official.libraries.size()));
        return new Resolution(version, side, official.gameJar, namedJar,
            compileClasspath, mappings, report);
    }

    /** Resolves an exact side-correct Mojang distribution without assuming published name mappings. */
    static Distribution resolveDistribution(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException("unsupported official distribution side: " + side);
        }
        VersionMetadata metadata = resolveVersion(version, cache, offline, refresh);
        return resolveDistribution(version, side, metadata, cache, offline, refresh);
    }

    private static VersionMetadata resolveVersion(
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        ArtifactCache.Resolved manifest = cache.fetch(
            "mojang", "version-manifest-v2", VERSION_MANIFEST, null, null,
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        Map<String, Object> manifestJson = readJson(manifest.file);
        Map<String, Object> versionEntry;
        try {
            versionEntry = findVersion(manifestJson, version);
        } catch (IllegalArgumentException absent) {
            // An existing cache may predate this release. Refresh only the mutable manifest;
            // offline requests and explicit refreshes must not trigger a second download.
            if (offline || refresh) throw absent;
            manifest = cache.fetch(
                "mojang", "version-manifest-v2", VERSION_MANIFEST, null, null,
                ArtifactCache.MAX_METADATA_BYTES, false, true);
            versionEntry = findVersion(readJson(manifest.file), version);
        }
        ArtifactCache.Resolved versionMetadata = cache.fetch(
            "mojang", "version/" + version, new URL(requiredString(versionEntry, "url")),
            "SHA-1", requiredString(versionEntry, "sha1"),
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        Map<String, Object> versionJson = readJson(versionMetadata.file);
        return new VersionMetadata(manifest, versionMetadata, versionJson);
    }

    private static Distribution resolveDistribution(
        String version,
        String side,
        VersionMetadata metadata,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        Map<String, Object> versionJson = metadata.versionJson;
        Map<String, Object> downloads = object(versionJson.get("downloads"), "version downloads");
        String downloadName = "client".equals(side) ? "client" : "server";
        ArtifactCache.Resolved distribution = download(cache, downloadName + '/' + version,
            object(downloads.get(downloadName), downloadName + " download"), offline, refresh,
            ArtifactCache.MAX_ARTIFACT_BYTES);

        GameArtifacts artifacts;
        if ("client".equals(side)) {
            artifacts = new GameArtifacts(
                distribution.file,
                resolveClientLibraries(cache, versionJson, offline, refresh));
        } else {
            artifacts = extractServer(cache, distribution);
        }
        return new Distribution(
            version, side, artifacts.gameJar, artifacts.libraries,
            metadata.manifest, metadata.versionMetadata, distribution, versionJson);
    }

    private static ArtifactCache.Resolved download(
        ArtifactCache cache,
        String logicalId,
        Map<String, Object> metadata,
        boolean offline,
        boolean refresh,
        long maximumBytes) throws Exception {
        return cache.fetch("mojang", logicalId, new URL(requiredString(metadata, "url")),
            "SHA-1", requiredString(metadata, "sha1"), maximumBytes, offline, refresh);
    }

    private static GameArtifacts extractServer(
        ArtifactCache cache,
        ArtifactCache.Resolved outer) throws Exception {
        // Bundled 1.18+ servers carry the game and every library as nested JARs. Each extraction
        // copies and hashes all of them, so a process extracts one verified bundle only once.
        String key = cache.root().getPath() + '\n' + outer.sha256;
        GameArtifacts known = EXTRACTED_SERVERS.get(key);
        if (known != null && known.present()) return known;
        ZipFile zip = new ZipFile(outer.file);
        try {
            List<? extends ZipEntry> versions = matching(zip, "META-INF/versions/", ".jar");
            File game;
            if (versions.isEmpty()) {
                game = outer.file;
            } else {
                if (versions.size() != 1) {
                    throw new IOException("server bundle contains " + versions.size() + " version JARs");
                }
                InputStream input = zip.getInputStream(versions.get(0));
                try {
                    game = cache.importStream(input, ArtifactCache.MAX_ARTIFACT_BYTES);
                } finally {
                    input.close();
                }
            }
            List<? extends ZipEntry> libraryEntries = matching(zip, "META-INF/libraries/", ".jar");
            List<File> libraries = new ArrayList<File>();
            Set<String> seen = new HashSet<String>();
            for (ZipEntry entry : libraryEntries) {
                InputStream input = zip.getInputStream(entry);
                File library;
                try {
                    library = cache.importStream(input, ArtifactCache.MAX_ARTIFACT_BYTES);
                } finally {
                    input.close();
                }
                String path = library.getCanonicalPath();
                if (seen.add(path)) libraries.add(library);
            }
            GameArtifacts result = new GameArtifacts(game, libraries);
            EXTRACTED_SERVERS.put(key, result);
            return result;
        } finally {
            zip.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<File> resolveClientLibraries(
        ArtifactCache cache,
        Map<String, Object> versionJson,
        boolean offline,
        boolean refresh) throws Exception {
        Object raw = versionJson.get("libraries");
        if (!(raw instanceof List)) throw new IllegalArgumentException("version metadata has no libraries");
        List<File> result = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        for (Object item : (List<Object>) raw) {
            Map<String, Object> library = object(item, "library entry");
            if (!libraryAllowed(library.get("rules"))) continue;
            Object rawDownloads = library.get("downloads");
            if (!(rawDownloads instanceof Map)) continue;
            Map<String, Object> libraryDownloads = (Map<String, Object>) rawDownloads;
            Object rawArtifact = libraryDownloads.get("artifact");
            if (!(rawArtifact instanceof Map)) continue;
            Map<String, Object> artifact = (Map<String, Object>) rawArtifact;
            String path = requiredString(artifact, "path");
            ArtifactCache.Resolved resolved = download(
                cache, "library/" + path, artifact, offline, refresh,
                ArtifactCache.MAX_ARTIFACT_BYTES);
            String canonical = resolved.file.getCanonicalPath();
            if (seen.add(canonical)) result.add(resolved.file);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static boolean libraryAllowed(Object rawRules) {
        if (!(rawRules instanceof List) || ((List<Object>) rawRules).isEmpty()) return true;
        boolean allowed = false;
        for (Object item : (List<Object>) rawRules) {
            Map<String, Object> rule = object(item, "library rule");
            if (!ruleMatches(rule)) continue;
            allowed = "allow".equals(string(rule.get("action")));
        }
        return allowed;
    }

    @SuppressWarnings("unchecked")
    private static boolean ruleMatches(Map<String, Object> rule) {
        if (rule.get("features") instanceof Map && !((Map<Object, Object>) rule.get("features")).isEmpty()) {
            return false;
        }
        Object rawOs = rule.get("os");
        if (!(rawOs instanceof Map)) return true;
        Map<String, Object> os = (Map<String, Object>) rawOs;
        String requiredName = string(os.get("name"));
        if (requiredName != null && !requiredName.equals(currentOsName())) return false;
        String requiredArch = string(os.get("arch"));
        if (requiredArch != null && !System.getProperty("os.arch", "").matches(requiredArch)) return false;
        String requiredVersion = string(os.get("version"));
        return requiredVersion == null
            || System.getProperty("os.version", "").matches(requiredVersion);
    }

    private static String currentOsName() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) return "windows";
        if (os.contains("mac")) return "osx";
        return "linux";
    }

    private static List<? extends ZipEntry> matching(ZipFile zip, String prefix, String suffix) {
        List<ZipEntry> result = new ArrayList<ZipEntry>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && entry.getName().startsWith(prefix)
                && entry.getName().endsWith(suffix)) result.add(entry);
        }
        Collections.sort(result, new Comparator<ZipEntry>() {
            @Override
            public int compare(ZipEntry left, ZipEntry right) {
                return left.getName().compareTo(right.getName());
            }
        });
        return result;
    }

    @SuppressWarnings("unchecked")
    static String verifyTargetArtifact(
        Map<String, Object> target,
        String version,
        String side,
        String distributionHash,
        String gameHash) throws Exception {
        String expectedNamespace = runtimeNamespace(version, side);
        if (version.equals(string(target.get("minecraftVersion")))
            && "authoritative".equals(string(target.get("minecraftVersionConfidence")))
            && expectedNamespace.equals(string(target.get("runtimeNamespace")))) {
            return "authoritative-target-version-and-namespace";
        }
        Object raw = target.get("gameArtifacts");
        if (!(raw instanceof List)) {
            throw new IllegalArgumentException("target has no exact version or game artifact evidence");
        }
        List<String> inspected = new ArrayList<String>();
        for (Object item : (List<Object>) raw) {
            if (!(item instanceof Map)) continue;
            String path = string(((Map<String, Object>) item).get("path"));
            if (path == null) continue;
            File file = new File(path);
            if (!file.isFile()) continue;
            String hash = ArtifactCache.sha256(file);
            inspected.add(file.getName() + '=' + hash);
            if (distributionHash.equals(hash) || gameHash.equals(hash)) return "target-artifact-sha256";
        }
        throw new IllegalArgumentException(
            "cannot prove that target is Minecraft " + version
                + "; no target game artifact matches the verified Mojang " + side + " artifact (inspected "
                + inspected + ')');
    }

    static String runtimeNamespace(String version, String side) {
        if (isNamedRelease(version)) return "mojmap";
        return "mojang-obf:" + version + ':' + side;
    }

    private static boolean isNamedRelease(String version) {
        int separator = version.indexOf('.');
        if (separator <= 0) return false;
        try {
            int major = Integer.parseInt(version.substring(0, separator));
            if (major > 26) return true;
            if (major < 26) return false;
            int minorEnd = separator + 1;
            while (minorEnd < version.length() && Character.isDigit(version.charAt(minorEnd))) {
                minorEnd++;
            }
            return minorEnd > separator + 1
                && Integer.parseInt(version.substring(separator + 1, minorEnd)) >= 1;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    static void remapJar(File inputFile, File outputFile, NameMappings.View mappings) throws Exception {
        ZipFile input = new ZipFile(inputFile);
        ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(outputFile.toPath()));
        Set<String> written = new HashSet<String>();
        try {
            List<? extends ZipEntry> entries = Collections.list(input.entries());
            Collections.sort(entries, new Comparator<ZipEntry>() {
                @Override
                public int compare(ZipEntry left, ZipEntry right) {
                    return left.getName().compareTo(right.getName());
                }
            });
            for (ZipEntry original : entries) {
                if (original.isDirectory() || signature(original.getName())) continue;
                byte[] content = read(input.getInputStream(original), ArtifactCache.MAX_ARTIFACT_BYTES);
                String name = original.getName();
                if (name.endsWith(".class")) {
                    String multiReleasePrefix = multiReleasePrefix(name);
                    content = mappings.remap(content);
                    name = multiReleasePrefix + new ClassReader(content).getClassName() + ".class";
                }
                if (!written.add(name)) throw new IOException("remapped JAR entry collision: " + name);
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(0L);
                output.putNextEntry(entry);
                output.write(content);
                output.closeEntry();
            }
        } finally {
            try {
                output.close();
            } finally {
                input.close();
            }
        }
    }

    private static String multiReleasePrefix(String entryName) {
        String prefix = "META-INF/versions/";
        if (!entryName.startsWith(prefix)) return "";
        int versionEnd = entryName.indexOf('/', prefix.length());
        return versionEnd < 0 ? "" : entryName.substring(0, versionEnd + 1);
    }

    private static boolean signature(String name) {
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        return upper.startsWith("META-INF/")
            && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA"));
    }

    private static byte[] read(InputStream input, long maximum) throws IOException {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if ((long) output.size() > maximum - read) {
                    throw new IOException("ZIP entry exceeds " + maximum + " bytes");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    private static void validateJar(File file) throws IOException {
        ZipFile zip = new ZipFile(file);
        try {
            int classes = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.getName().endsWith(".class")) classes++;
            }
            if (classes == 0) throw new IOException("prepared compile JAR contains no classes: " + file);
        } finally {
            zip.close();
        }
    }

    private static Map<String, Object> readJson(File file) throws IOException {
        return Json.decodeObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findVersion(Map<String, Object> manifest, String version) {
        Object raw = manifest.get("versions");
        if (!(raw instanceof List)) throw new IllegalArgumentException("Mojang manifest has no versions array");
        for (Object item : (List<Object>) raw) {
            Map<String, Object> candidate = object(item, "version entry");
            if (version.equals(string(candidate.get("id")))) return candidate;
        }
        throw new IllegalArgumentException("Minecraft version is not in Mojang manifest: " + version);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    private static String requiredString(Map<String, Object> object, String name) {
        String value = string(object.get(name));
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("metadata field is absent: " + name);
        }
        return value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static final class Resolution {
        final String version;
        final String side;
        final File runtimeGameJar;
        final File namedGameJar;
        final List<File> compileClasspath;
        final NameMappings mappings;
        final Map<String, Object> report;

        Resolution(
            String version,
            String side,
            File runtimeGameJar,
            File namedGameJar,
            List<File> compileClasspath,
            NameMappings mappings,
            Map<String, Object> report) {
            this.version = version;
            this.side = side;
            this.runtimeGameJar = runtimeGameJar;
            this.namedGameJar = namedGameJar;
            this.compileClasspath = Collections.unmodifiableList(new ArrayList<File>(compileClasspath));
            this.mappings = mappings;
            this.report = report;
        }
    }

    static final class Distribution {
        final String version;
        final String side;
        final File gameJar;
        final List<File> libraries;
        final ArtifactCache.Resolved manifest;
        final ArtifactCache.Resolved versionMetadata;
        final ArtifactCache.Resolved distribution;
        final Map<String, Object> versionJson;

        Distribution(
            String version,
            String side,
            File gameJar,
            List<File> libraries,
            ArtifactCache.Resolved manifest,
            ArtifactCache.Resolved versionMetadata,
            ArtifactCache.Resolved distribution,
            Map<String, Object> versionJson) {
            this.version = version;
            this.side = side;
            this.gameJar = gameJar;
            this.libraries = Collections.unmodifiableList(new ArrayList<File>(libraries));
            this.manifest = manifest;
            this.versionMetadata = versionMetadata;
            this.distribution = distribution;
            this.versionJson = versionJson;
        }
    }

    private static final class GameArtifacts {
        final File gameJar;
        final List<File> libraries;

        GameArtifacts(File gameJar, List<File> libraries) {
            this.gameJar = gameJar;
            this.libraries = Collections.unmodifiableList(new ArrayList<File>(libraries));
        }

        boolean present() {
            if (!gameJar.isFile()) return false;
            for (File library : libraries) if (!library.isFile()) return false;
            return true;
        }
    }

    private static final class VersionMetadata {
        final ArtifactCache.Resolved manifest;
        final ArtifactCache.Resolved versionMetadata;
        final Map<String, Object> versionJson;

        VersionMetadata(
            ArtifactCache.Resolved manifest,
            ArtifactCache.Resolved versionMetadata,
            Map<String, Object> versionJson) {
            this.manifest = manifest;
            this.versionMetadata = versionMetadata;
            this.versionJson = versionJson;
        }
    }
}
