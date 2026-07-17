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

/** Official Mojang metadata/mappings provider, initially certified for obfuscated dedicated servers. */
final class MojangProvider {
    private static final URL VERSION_MANIFEST;
    private static final String ENGINE_VERSION = "mojang-proguard-asm-3";

    static {
        try {
            VERSION_MANIFEST = new URL(
                "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        } catch (Exception impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private MojangProvider() {}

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
                "the Mojang Phase 1A provider supports vanilla targets only; detected loader=" + loader);
        }
        if (!"dedicated-server".equals(side)) {
            throw new IllegalArgumentException(
                "the Mojang Phase 1A provider supports dedicated-server targets only; detected side=" + side);
        }

        String detectedVersion = string(target.get("minecraftVersion"));
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (!"1.20.1".equals(version)) {
            throw new IllegalArgumentException(
                "the Mojang Phase 1A provider is currently restricted to Vanilla 1.20.1; requested "
                    + version);
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (runtimeNamespace != null
            && !runtimeNamespace.equals("mojang-obf:" + version + ":dedicated-server")) {
            throw new IllegalArgumentException(
                "target runtime namespace is " + runtimeNamespace
                    + "; expected mojang-obf:" + version + ":dedicated-server");
        }

        ArtifactCache.Resolved manifest = cache.fetch(
            "mojang", "version-manifest-v2", VERSION_MANIFEST, null, null,
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        Map<String, Object> manifestJson = readJson(manifest.file);
        Map<String, Object> versionEntry = findVersion(manifestJson, version);
        ArtifactCache.Resolved versionMetadata = cache.fetch(
            "mojang", "version/" + version, new URL(requiredString(versionEntry, "url")),
            "SHA-1", requiredString(versionEntry, "sha1"),
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        Map<String, Object> versionJson = readJson(versionMetadata.file);
        Map<String, Object> downloads = object(versionJson.get("downloads"), "version downloads");
        ArtifactCache.Resolved outerServer = download(cache, "server/" + version,
            object(downloads.get("server"), "server download"), offline, refresh,
            ArtifactCache.MAX_ARTIFACT_BYTES);
        ArtifactCache.Resolved mappingsArtifact = download(cache, "server-mappings/" + version,
            object(downloads.get("server_mappings"), "server mappings download"), offline, refresh,
            ArtifactCache.MAX_METADATA_BYTES);

        ExtractedServer extracted = extractServer(cache, outerServer.file);
        String gameHash = ArtifactCache.sha256(extracted.gameJar);
        String identityProof = verifyTargetArtifact(target, version, outerServer.sha256, gameHash);

        NameMappings mappings = NameMappings.parseMojang(mappingsArtifact.file.toPath());
        if (mappings.classCount() == 0 || mappings.methodCount() == 0) {
            throw new IOException("Mojang mappings contain no classes or methods for " + version);
        }
        String preparedKey = ENGINE_VERSION + '\n' + version + "\ndedicated-server\n"
            + gameHash + '\n' + mappingsArtifact.sha256;
        File namedJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) System.err.println("[mcrepl] generating Mojmap compile JAR for " + version);
                remapJar(extracted.gameJar, output,
                    mappings.obfuscatedToNamed(ClassHierarchy.fromJar(extracted.gameJar)));
            }
        });
        validateJar(namedJar);

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(namedJar);
        compileClasspath.addAll(extracted.libraries);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mojang");
        report.put("minecraftVersion", version);
        report.put("side", "dedicated-server");
        report.put("sourceNamespace", "mojmap");
        report.put("runtimeNamespace", "mojang-obf:" + version + ":dedicated-server");
        report.put("identityProof", identityProof);
        report.put("manifestSha256", manifest.sha256);
        report.put("versionMetadataSha256", versionMetadata.sha256);
        report.put("outerServerSha256", outerServer.sha256);
        report.put("gameJarSha256", gameHash);
        report.put("mappingsSha256", mappingsArtifact.sha256);
        report.put("mappingClasses", Integer.valueOf(mappings.classCount()));
        report.put("mappingFields", Integer.valueOf(mappings.fieldCount()));
        report.put("mappingMethods", Integer.valueOf(mappings.methodCount()));
        report.put("compileJar", namedJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(namedJar));
        report.put("libraryCount", Integer.valueOf(extracted.libraries.size()));
        return new Resolution(version, extracted.gameJar, namedJar, compileClasspath, mappings, report);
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

    private static ExtractedServer extractServer(ArtifactCache cache, File outer) throws Exception {
        ZipFile zip = new ZipFile(outer);
        try {
            List<? extends ZipEntry> versions = matching(zip, "META-INF/versions/", ".jar");
            File game;
            if (versions.isEmpty()) {
                game = outer;
            } else {
                if (versions.size() != 1) {
                    throw new IOException("server bundle contains " + versions.size() + " version JARs");
                }
                InputStream input = zip.getInputStream(versions.get(0));
                try {
                    game = cache.importStream(versions.get(0).getName(), input,
                        ArtifactCache.MAX_ARTIFACT_BYTES);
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
                    library = cache.importStream(entry.getName(), input, ArtifactCache.MAX_ARTIFACT_BYTES);
                } finally {
                    input.close();
                }
                String path = library.getCanonicalPath();
                if (seen.add(path)) libraries.add(library);
            }
            return new ExtractedServer(game, libraries);
        } finally {
            zip.close();
        }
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
    private static String verifyTargetArtifact(
        Map<String, Object> target,
        String version,
        String outerHash,
        String gameHash) throws Exception {
        String expectedNamespace = "mojang-obf:" + version + ":dedicated-server";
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
            if (outerHash.equals(hash) || gameHash.equals(hash)) return "target-artifact-sha256";
        }
        throw new IllegalArgumentException(
            "cannot prove that target is Minecraft " + version
                + "; no target game artifact matches the verified Mojang server (inspected "
                + inspected + ')');
    }

    private static void remapJar(File inputFile, File outputFile, NameMappings.View mappings) throws Exception {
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
                    content = mappings.remap(content);
                    name = new ClassReader(content).getClassName() + ".class";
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
        final File runtimeGameJar;
        final File namedGameJar;
        final List<File> compileClasspath;
        final NameMappings mappings;
        final Map<String, Object> report;

        Resolution(
            String version,
            File runtimeGameJar,
            File namedGameJar,
            List<File> compileClasspath,
            NameMappings mappings,
            Map<String, Object> report) {
            this.version = version;
            this.runtimeGameJar = runtimeGameJar;
            this.namedGameJar = namedGameJar;
            this.compileClasspath = Collections.unmodifiableList(new ArrayList<File>(compileClasspath));
            this.mappings = mappings;
            this.report = report;
        }
    }

    private static final class ExtractedServer {
        final File gameJar;
        final List<File> libraries;

        ExtractedServer(File gameJar, List<File> libraries) {
            this.gameJar = gameJar;
            this.libraries = libraries;
        }
    }
}
