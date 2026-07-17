package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact Forge mapping provider, beginning with the classic MCP/SRG generation. */
final class ForgeProvider {
    private static final String VERSION = "1.7.10";
    private static final String LOADER_VERSION = "10.13.4.1614";
    private static final String MCP_VERSION = "stable-12";
    private static final String USERDEV_COORDINATE =
        "1.7.10-10.13.4.1614-1.7.10";
    private static final String USERDEV_SHA1 =
        "5670a6438e76598e1d6e4e190982d80a0d626a7c";
    private static final String ENGINE_VERSION = "forge-mcp-srg-asm-1";

    private ForgeProvider() {}

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (!"forge".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the Forge provider requires a Forge target");
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Forge provider requires a client or dedicated-server distribution; detected side=" + side);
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
        if (!"authoritative".equals(string(target.get("minecraftVersionConfidence")))) {
            throw new IllegalArgumentException(
                "Forge mapped source requires an authoritative target Minecraft version");
        }
        if (!VERSION.equals(version)) {
            throw new IllegalArgumentException(
                "the Forge MCP provider currently supports 1.7.10; requested " + version);
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (!LOADER_VERSION.equals(loaderVersion)) {
            throw new IllegalArgumentException(
                "Forge 1.7.10 profile requires Loader " + LOADER_VERSION
                    + "; target reports " + loaderVersion);
        }
        String expectedRuntime = "forge-srg:" + VERSION;
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (!expectedRuntime.equals(runtimeNamespace)) {
            throw new IllegalArgumentException(
                "Forge 1.7.10 provider expected runtime namespace " + expectedRuntime
                    + "; detected " + runtimeNamespace);
        }
        if (!"mcp".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Forge 1.7.10 source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=mcp");
        }

        final MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        final ArtifactCache.Resolved userdev = cache.fetch(
            "forge",
            "userdev/" + USERDEV_COORDINATE,
            new URL("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                + USERDEV_COORDINATE + "/forge-" + USERDEV_COORDINATE + "-userdev.jar"),
            "SHA-1",
            USERDEV_SHA1,
            ArtifactCache.MAX_ARTIFACT_BYTES,
            offline,
            refresh);
        String packagedSrg = MappingArtifacts.readText(
            userdev.file, "conf/packaged.srg", "Forge 1.7.10 userdev");
        String methodsCsv = MappingArtifacts.readText(
            userdev.file, "conf/methods.csv", "Forge 1.7.10 userdev");
        String fieldsCsv = MappingArtifacts.readText(
            userdev.file, "conf/fields.csv", "Forge 1.7.10 userdev");
        final NameMappings officialToSrg = NameMappings.parseSrg(packagedSrg);
        final NameMappings srgToMcp = officialToSrg.targetRenameOverlay(
            parseNameCsv(methodsCsv, "methods.csv"),
            parseNameCsv(fieldsCsv, "fields.csv"));
        if (officialToSrg.classCount() == 0 || officialToSrg.methodCount() == 0
            || srgToMcp.methodCount() == 0) {
            throw new IOException("Forge 1.7.10 userdev mappings are empty or incomplete");
        }

        final String gameSha256 = ArtifactCache.sha256(official.gameJar);
        String preparedKey = ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
            + MCP_VERSION + '\n' + gameSha256 + '\n' + userdev.sha256;
        final File mcpGameJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Forge " + MCP_VERSION + ' ' + side
                        + " compile JAR for " + VERSION);
                }
                File srgJar = File.createTempFile("mcrepl-forge-srg-", ".jar", output.getParentFile());
                try {
                    MojangProvider.remapJar(
                        official.gameJar,
                        srgJar,
                        officialToSrg.namedToObfuscated(ClassHierarchy.fromJar(official.gameJar)));
                    MojangProvider.remapJar(
                        srgJar,
                        output,
                        srgToMcp.namedToObfuscated(ClassHierarchy.fromJar(srgJar)));
                } finally {
                    Files.deleteIfExists(srgJar.toPath());
                }
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(mcpGameJar);
        compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "mcp-to-forge-srg", mcpGameJar, srgToMcp.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "forge");
        report.put("sourceNamespace", "mcp");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("identityProof", "authoritative-forge-version-loader-and-srg-runtime");
        report.put("mappingPipeline", "mcp->forge-srg");
        report.put("mappingVersion", MCP_VERSION);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", gameSha256);
        report.put("userdevCoordinate", USERDEV_COORDINATE);
        report.put("userdevSha256", userdev.sha256);
        report.put("srgClasses", Integer.valueOf(officialToSrg.classCount()));
        report.put("srgFields", Integer.valueOf(officialToSrg.fieldCount()));
        report.put("srgMethods", Integer.valueOf(officialToSrg.methodCount()));
        report.put("mcpFields", Integer.valueOf(srgToMcp.fieldCount()));
        report.put("mcpMethods", Integer.valueOf(srgToMcp.methodCount()));
        report.put("compileInput", "verified-mojang-distribution-unpatched");
        report.put("compileJar", mcpGameJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(mcpGameJar));
        report.put("libraryCount", Integer.valueOf(official.libraries.size()));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    private static Map<String, String> parseNameCsv(String text, String label) {
        String[] lines = text.split("\\r?\\n");
        if (lines.length == 0) throw new IllegalArgumentException(label + " is empty");
        List<String> header = csvRow(lines[0], label, 1);
        if (header.size() < 2 || !"searge".equals(header.get(0)) || !"name".equals(header.get(1))) {
            throw new IllegalArgumentException(label + " has an unexpected header");
        }
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (int index = 1; index < lines.length; index++) {
            if (lines[index].isEmpty()) continue;
            List<String> row = csvRow(lines[index], label, index + 1);
            if (row.size() < 2 || row.get(0).isEmpty() || row.get(1).isEmpty()) {
                throw new IllegalArgumentException(label + " has an invalid row at line " + (index + 1));
            }
            String previous = result.put(row.get(0), row.get(1));
            if (previous != null && !previous.equals(row.get(1))) {
                throw new IllegalArgumentException(label + " has conflicting names for " + row.get(0));
            }
        }
        return result;
    }

    private static List<String> csvRow(String line, String label, int lineNumber) {
        List<String> result = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char value = line.charAt(index);
            if (value == '"') {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    field.append('"');
                    index++;
                } else {
                    quoted = !quoted;
                }
            } else if (value == ',' && !quoted) {
                result.add(field.toString());
                field.setLength(0);
            } else {
                field.append(value);
            }
        }
        if (quoted) throw new IllegalArgumentException(label + " has an unterminated quote at line " + lineNumber);
        result.add(field.toString());
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException(label + " is absent or invalid");
        }
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
