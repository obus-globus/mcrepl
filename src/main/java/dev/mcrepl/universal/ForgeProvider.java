package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact Forge friendly-source providers across classic SRG, TSRG1, and official TSRG2. */
final class ForgeProvider {
    private static final String ENGINE_VERSION = "forge-mapped-source-asm-3";
    private static final String MAVEN = "https://maven.minecraftforge.net/";
    private static final Map<String, Profile> PROFILES = profiles();

    private ForgeProvider() {}

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Profile profile : PROFILES.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "forge");
            row.put("minecraftVersion", profile.version);
            row.put("loaderVersion", profile.loaderVersion);
            row.put("sourceNamespace", profile.sourceNamespace);
            row.put("runtimeNamespace", profile.runtimeNamespace);
            row.put("mappingVersion", profile.mappingVersion);
            row.put("mappingFormat", profile.mappingFormat);
            row.put("artifact", profile.forgeCoordinate + ':' + profile.forgeClassifier);
            row.put("dedicatedServerLiveCertified", Boolean.TRUE);
            row.put("clientProviderCertified", Boolean.valueOf("1.7.10".equals(profile.version)));
            result.add(row);
        }
        return result;
    }

    /** Resolves the pinned MCP/SRG inputs without imposing a Forge runtime target. */
    static McpProfile resolveMcpProfile(
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        Profile profile = PROFILES.get(version);
        if (profile == null || !"mcp".equals(profile.sourceNamespace)) {
            throw new IllegalArgumentException("no pinned MCP profile exists for Minecraft " + version);
        }
        ArtifactCache.Resolved forgeArtifact = fetchForgeArtifact(
            profile, cache, offline, refresh);
        MappingSet mappings = mappings(
            profile, forgeArtifact, null, cache, offline, refresh);
        if (mappings.officialToSrg.classCount() == 0
            || mappings.officialToSrg.methodCount() == 0
            || mappings.srgToMcp == null
            || mappings.srgToMcp.methodCount() == 0) {
            throw new IOException("MCP " + version + " mappings are empty or incomplete");
        }
        return new McpProfile(
            profile.version,
            profile.mappingVersion,
            profile.mappingFormat,
            profile.forgeCoordinate,
            profile.forgeClassifier,
            forgeArtifact.sha256,
            mappings.officialToSrg,
            mappings.srgToMcp,
            mappings.inputKey,
            mappings.report);
    }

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
        Profile profile = PROFILES.get(version);
        if (profile == null) {
            throw new IllegalArgumentException(
                "the Forge mapped-source provider supports exact profiles " + PROFILES.keySet()
                    + "; requested " + version);
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (!profile.loaderVersion.equals(loaderVersion)) {
            throw new IllegalArgumentException(
                "Forge " + version + " profile requires Loader " + profile.loaderVersion
                    + "; target reports " + loaderVersion);
        }
        String expectedRuntime = "mojmap".equals(profile.runtimeNamespace)
            ? "mojmap" : profile.runtimeNamespace + ':' + version;
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        String unversionedRuntime = profile.runtimeNamespace + ":unknown";
        boolean loaderBoundRuntime = unversionedRuntime.equals(runtimeNamespace)
            && requestedVersion != null;
        if (!expectedRuntime.equals(runtimeNamespace) && !loaderBoundRuntime) {
            throw new IllegalArgumentException(
                "Forge " + version + " provider expected runtime namespace " + expectedRuntime
                    + "; detected " + runtimeNamespace);
        }
        String versionConfidence = string(target.get("minecraftVersionConfidence"));
        boolean authoritativeVersion = "authoritative".equals(versionConfidence);
        if (!authoritativeVersion && requestedVersion == null && detectedVersion == null) {
            throw new IllegalArgumentException(
                "Forge mapped source requires a detected Minecraft version or --minecraft=<exact-version>");
        }
        if (!profile.sourceNamespace.equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Forge " + version + " source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=" + profile.sourceNamespace);
        }

        final MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        final MojangProvider.Resolution mojmap = "mojmap".equals(profile.sourceNamespace)
            ? MojangProvider.resolveOfficial(version, side, cache, offline, refresh, verbose) : null;
        ArtifactCache.Resolved forgeArtifact = fetchForgeArtifact(
            profile, cache, offline, refresh);
        final MappingSet mappings = mappings(
            profile, forgeArtifact,
            mojmap == null ? null : mojmap.mappings.invertedClassNames(),
            cache, offline, refresh);
        boolean identityMappings = "identity".equals(profile.mappingFormat);
        if ((!identityMappings && (mappings.officialToSrg.classCount() == 0
            || mappings.officialToSrg.methodCount() == 0))
            || ("mcp".equals(profile.sourceNamespace)
                && (mappings.srgToMcp == null || mappings.srgToMcp.methodCount() == 0))) {
            throw new IOException("Forge " + version + " mappings are empty or incomplete");
        }

        final String gameSha256 = ArtifactCache.sha256(official.gameJar);
        final File compileJar;
        List<File> compileClasspath = new ArrayList<File>();
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        if (mojmap != null) {
            compileJar = mojmap.namedGameJar;
            compileClasspath.addAll(mojmap.compileClasspath);
            if (identityMappings) {
                stages.add(new MappedSourceProvider.Stage(
                    "mojmap-identity", mojmap.namedGameJar, NameMappings.identity()));
            } else {
                stages.add(new MappedSourceProvider.Stage(
                    "mojmap-to-official", mojmap.namedGameJar, mojmap.mappings));
                stages.add(new MappedSourceProvider.Stage(
                    "official-to-forge-srg", official.gameJar, mappings.officialToSrg));
            }
        } else {
            String preparedKey = ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
                + profile.mappingVersion + '\n' + gameSha256 + '\n' + mappings.inputKey;
            compileJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
                @Override
                public void build(File output) throws Exception {
                    if (verbose) {
                        System.err.println("[mcrepl] generating Forge " + profile.mappingVersion + ' '
                            + side + " compile JAR for " + profile.version);
                    }
                    File srgJar = File.createTempFile(
                        "mcrepl-forge-srg-", ".jar", output.getParentFile());
                    try {
                        MojangProvider.remapJar(
                            official.gameJar,
                            srgJar,
                            mappings.officialToSrg.namedToObfuscated(
                                ClassHierarchy.fromJar(official.gameJar)));
                        MojangProvider.remapJar(
                            srgJar,
                            output,
                            mappings.srgToMcp.namedToObfuscated(ClassHierarchy.fromJar(srgJar)));
                    } finally {
                        Files.deleteIfExists(srgJar.toPath());
                    }
                }
            });
            compileClasspath.add(compileJar);
            compileClasspath.addAll(official.libraries);
            stages.add(new MappedSourceProvider.Stage(
                "mcp-to-forge-srg", compileJar, mappings.srgToMcp.inverted()));
        }

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "forge");
        report.put("sourceNamespace", profile.sourceNamespace);
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("identityProof", authoritativeVersion
            && !loaderBoundRuntime ? "authoritative-forge-version-loader-and-runtime"
            : "exact-forge-loader-profile-and-runtime");
        report.put("minecraftVersionConfidence", versionConfidence);
        report.put("mappingPipeline", profile.sourceNamespace + "->" + profile.runtimeNamespace);
        report.put("mappingFormat", profile.mappingFormat);
        report.put("mappingVersion", profile.mappingVersion);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", gameSha256);
        report.put("forgeArtifactCoordinate", profile.forgeCoordinate);
        report.put("forgeArtifactClassifier", profile.forgeClassifier);
        report.put("forgeArtifactSha256", forgeArtifact.sha256);
        report.putAll(mappings.report);
        report.put("srgClasses", Integer.valueOf(mappings.officialToSrg.classCount()));
        report.put("srgFields", Integer.valueOf(mappings.officialToSrg.fieldCount()));
        report.put("srgMethods", Integer.valueOf(mappings.officialToSrg.methodCount()));
        if (mappings.srgToMcp != null) {
            report.put("mcpFields", Integer.valueOf(mappings.srgToMcp.fieldCount()));
            report.put("mcpMethods", Integer.valueOf(mappings.srgToMcp.methodCount()));
        }
        report.put("compileInput", "verified-mojang-distribution-unpatched");
        report.put("compileJar", compileJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(compileJar));
        report.put("libraryCount", Integer.valueOf(official.libraries.size()));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    private static ArtifactCache.Resolved fetchForgeArtifact(
        Profile profile,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        return cache.fetch(
            "forge",
            profile.forgeClassifier + "/" + profile.forgeCoordinate,
            new URL(MAVEN + "net/minecraftforge/forge/" + profile.forgeCoordinate
                + "/forge-" + profile.forgeCoordinate + '-' + profile.forgeClassifier + ".jar"),
            "SHA-1",
            profile.forgeSha1,
            ArtifactCache.MAX_ARTIFACT_BYTES,
            offline,
            refresh);
    }

    private static MappingSet mappings(
        Profile profile,
        ArtifactCache.Resolved forgeArtifact,
        Map<String, String> targetClassOverrides,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        String srgText;
        ArtifactCache.Resolved namesArtifact = null;
        ArtifactCache.Resolved configArtifact = null;
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        if ("identity".equals(profile.mappingFormat)) {
            srgText = null;
        } else if ("classic-srg".equals(profile.mappingFormat)) {
            srgText = MappingArtifacts.readText(
                forgeArtifact.file, "conf/packaged.srg", "Forge " + profile.version + " userdev");
        } else if ("lzma-srg".equals(profile.mappingFormat)) {
            byte[] compressed = MappingArtifacts.readBytes(
                forgeArtifact.file,
                "deobfuscation_data-" + profile.version + ".lzma",
                "Forge " + profile.version + " universal");
            srgText = MappingArtifacts.decompressLzma(
                compressed, "Forge " + profile.version + " deobfuscation table");
        } else if ("tsrg-v1".equals(profile.mappingFormat)
            || "tsrg-v2-official".equals(profile.mappingFormat)) {
            Map<String, Object> userdevConfig = Json.decodeObject(MappingArtifacts.readText(
                forgeArtifact.file, "config.json", "Forge " + profile.version + " userdev3"));
            if (!profile.configCoordinate.equals(string(userdevConfig.get("mcp")))) {
                throw new IOException("Forge " + profile.version + " userdev3 declares unexpected MCPConfig "
                    + userdevConfig.get("mcp"));
            }
            configArtifact = fetchMcp(
                cache, "mcp_config", profile.configCoordinate, profile.configSha1,
                offline, refresh);
            srgText = MappingArtifacts.readText(
                configArtifact.file, "config/joined.tsrg", "Forge " + profile.version + " MCPConfig");
            report.put("mcpConfigCoordinate", profile.configCoordinate);
            report.put("mcpConfigSha256", configArtifact.sha256);
        } else {
            throw new AssertionError("unknown Forge mapping format " + profile.mappingFormat);
        }

        NameMappings officialToSrg;
        if ("identity".equals(profile.mappingFormat)) {
            officialToSrg = NameMappings.identity();
        } else if ("tsrg-v1".equals(profile.mappingFormat)) {
            officialToSrg = NameMappings.parseTsrg(srgText);
        } else if ("tsrg-v2-official".equals(profile.mappingFormat)) {
            if (targetClassOverrides == null || targetClassOverrides.isEmpty()) {
                throw new IOException("Forge " + profile.version + " TSRG2 requires Mojmap classes");
            }
            officialToSrg = NameMappings.parseTsrg2(srgText, targetClassOverrides);
        } else {
            officialToSrg = NameMappings.parseSrg(srgText);
        }

        NameMappings srgToMcp = null;
        if ("mcp".equals(profile.sourceNamespace)) {
            String methodsCsv;
            String fieldsCsv;
            if (profile.namesCoordinate == null) {
                methodsCsv = MappingArtifacts.readText(
                    forgeArtifact.file, "conf/methods.csv", "Forge " + profile.version + " userdev");
                fieldsCsv = MappingArtifacts.readText(
                    forgeArtifact.file, "conf/fields.csv", "Forge " + profile.version + " userdev");
            } else {
                namesArtifact = fetchMcp(
                    cache, profile.namesArtifact, profile.namesCoordinate, profile.namesSha1,
                    offline, refresh);
                methodsCsv = MappingArtifacts.readText(
                    namesArtifact.file, "methods.csv", "Forge " + profile.version + " MCP names");
                fieldsCsv = MappingArtifacts.readText(
                    namesArtifact.file, "fields.csv", "Forge " + profile.version + " MCP names");
                report.put("mcpNamesCoordinate", profile.namesCoordinate);
                report.put("mcpNamesSha256", namesArtifact.sha256);
            }
            srgToMcp = officialToSrg.targetRenameOverlay(
                parseNameCsv(methodsCsv, "methods.csv"),
                parseNameCsv(fieldsCsv, "fields.csv"));
        }
        String inputKey = forgeArtifact.sha256
            + (configArtifact == null ? "" : '\n' + configArtifact.sha256)
            + (namesArtifact == null ? "" : '\n' + namesArtifact.sha256);
        return new MappingSet(officialToSrg, srgToMcp, inputKey, report);
    }

    private static ArtifactCache.Resolved fetchMcp(
        ArtifactCache cache,
        String artifact,
        String coordinate,
        String sha1,
        boolean offline,
        boolean refresh) throws Exception {
        String plainCoordinate = coordinate.endsWith("@zip")
            ? coordinate.substring(0, coordinate.length() - 4) : coordinate;
        String[] parts = plainCoordinate.split(":");
        if (parts.length != 3 || !"de.oceanlabs.mcp".equals(parts[0]) || !artifact.equals(parts[1])) {
            throw new IllegalArgumentException("invalid pinned MCP coordinate " + coordinate);
        }
        String path = "de/oceanlabs/mcp/" + artifact + '/' + parts[2] + '/'
            + artifact + '-' + parts[2] + ".zip";
        return cache.fetch(
            "forge",
            artifact + '/' + parts[2],
            new URL(MAVEN + path),
            "SHA-1",
            sha1,
            ArtifactCache.MAX_ARTIFACT_BYTES,
            offline,
            refresh);
    }

    private static Map<String, Profile> profiles() {
        Map<String, Profile> profiles = new LinkedHashMap<String, Profile>();
        add(profiles, new Profile(
            "1.7.10", "10.13.4.1614", "mcp", "forge-srg",
            "stable-12", "classic-srg",
            "1.7.10-10.13.4.1614-1.7.10", "userdev",
            "5670a6438e76598e1d6e4e190982d80a0d626a7c",
            null, null, null, null, null));
        add(profiles, new Profile(
            "1.8.9", "11.15.1.2318", "mcp", "forge-srg",
            "stable-22", "lzma-srg",
            "1.8.9-11.15.1.2318-1.8.9", "universal",
            "beda619c465af293e63952dd573c137c17c0a4cd",
            "mcp_stable",
            "de.oceanlabs.mcp:mcp_stable:22-1.8.9",
            "a0ac11737e5e8100f91c65b66da02b1fbbf08809", null, null));
        add(profiles, new Profile(
            "1.12.2", "14.23.5.2859", "mcp", "forge-srg",
            "stable-39", "tsrg-v1",
            "1.12.2-14.23.5.2859", "userdev3",
            "0b9554199c66d6d109383ac917ed022392a76cdf",
            "mcp_stable",
            "de.oceanlabs.mcp:mcp_stable:39-1.12",
            "eead02d7aea31dcd0e2080cac702720a0b979a6e",
            "de.oceanlabs.mcp:mcp_config:1.12.2-20200226.224830@zip",
            "72e1b936f56e0dd394c64caf9c86af01f64dc979"));
        add(profiles, new Profile(
            "1.13.2", "25.0.223", "mcp", "forge-srg",
            "stable-47", "tsrg-v1",
            "1.13.2-25.0.223", "userdev",
            "debc0ea089303392fdb629e27f5876a899612253",
            "mcp_stable",
            "de.oceanlabs.mcp:mcp_stable:47-1.13.2",
            "4bd078817fec520328d05efd42d77cd0f48c90e0",
            "de.oceanlabs.mcp:mcp_config:1.13.2-20190213.203750@zip",
            "b2e3d59e19521e1040e11d97db22d41bb9065a38"));
        add(profiles, new Profile(
            "1.16.5", "36.2.42", "mcp", "forge-srg",
            "snapshot-20210309", "tsrg-v1",
            "1.16.5-36.2.42", "userdev",
            "9d5c2141274d4396a9eccda74f78d45842d1cbfd",
            "mcp_snapshot",
            "de.oceanlabs.mcp:mcp_snapshot:20210309-1.16.5",
            "f6273df8817a92d41cf417a1a5935c08e09035ec",
            "de.oceanlabs.mcp:mcp_config:1.16.5-20210115.111550@zip",
            "a81464c686be42933aacac7898f8c0d50edccf51"));
        add(profiles, new Profile(
            "1.20.1", "47.4.2", "mojmap", "forge-official-srg",
            "official+20230612.114412", "tsrg-v2-official",
            "1.20.1-47.4.2", "userdev",
            "665a133c8a931dfb53eea959ccd66ac8f3d43757",
            null, null, null,
            "de.oceanlabs.mcp:mcp_config:1.20.1-20230612.114412@zip",
            "c7d29380ddb38becad7c0819b5b325e43bca23f0"));
        add(profiles, new Profile(
            "26.2", "65.0.4", "mojmap", "mojmap",
            "identity", "identity",
            "26.2-65.0.4", "userdev",
            "54fdd829318bde99f31dc060939ae783accd19b9",
            null, null, null, null, null));
        return profiles;
    }

    private static void add(Map<String, Profile> profiles, Profile profile) {
        if (profiles.put(profile.version, profile) != null) {
            throw new AssertionError("duplicate Forge profile " + profile.version);
        }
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

    private static final class MappingSet {
        final NameMappings officialToSrg;
        final NameMappings srgToMcp;
        final String inputKey;
        final Map<String, Object> report;

        MappingSet(
            NameMappings officialToSrg,
            NameMappings srgToMcp,
            String inputKey,
            Map<String, Object> report) {
            this.officialToSrg = officialToSrg;
            this.srgToMcp = srgToMcp;
            this.inputKey = inputKey;
            this.report = report;
        }
    }

    static final class McpProfile {
        final String version;
        final String mappingVersion;
        final String mappingFormat;
        final String forgeCoordinate;
        final String forgeClassifier;
        final String forgeArtifactSha256;
        final NameMappings officialToSrg;
        final NameMappings srgToMcp;
        final String inputKey;
        final Map<String, Object> report;

        McpProfile(
            String version,
            String mappingVersion,
            String mappingFormat,
            String forgeCoordinate,
            String forgeClassifier,
            String forgeArtifactSha256,
            NameMappings officialToSrg,
            NameMappings srgToMcp,
            String inputKey,
            Map<String, Object> report) {
            this.version = version;
            this.mappingVersion = mappingVersion;
            this.mappingFormat = mappingFormat;
            this.forgeCoordinate = forgeCoordinate;
            this.forgeClassifier = forgeClassifier;
            this.forgeArtifactSha256 = forgeArtifactSha256;
            this.officialToSrg = officialToSrg;
            this.srgToMcp = srgToMcp;
            this.inputKey = inputKey;
            this.report = new LinkedHashMap<String, Object>(report);
        }
    }

    private static final class Profile {
        final String version;
        final String loaderVersion;
        final String sourceNamespace;
        final String runtimeNamespace;
        final String mappingVersion;
        final String mappingFormat;
        final String forgeCoordinate;
        final String forgeClassifier;
        final String forgeSha1;
        final String namesArtifact;
        final String namesCoordinate;
        final String namesSha1;
        final String configCoordinate;
        final String configSha1;

        Profile(
            String version,
            String loaderVersion,
            String sourceNamespace,
            String runtimeNamespace,
            String mappingVersion,
            String mappingFormat,
            String forgeCoordinate,
            String forgeClassifier,
            String forgeSha1,
            String namesArtifact,
            String namesCoordinate,
            String namesSha1,
            String configCoordinate,
            String configSha1) {
            this.version = version;
            this.loaderVersion = loaderVersion;
            this.sourceNamespace = sourceNamespace;
            this.runtimeNamespace = runtimeNamespace;
            this.mappingVersion = mappingVersion;
            this.mappingFormat = mappingFormat;
            this.forgeCoordinate = forgeCoordinate;
            this.forgeClassifier = forgeClassifier;
            this.forgeSha1 = forgeSha1;
            this.namesArtifact = namesArtifact;
            this.namesCoordinate = namesCoordinate;
            this.namesSha1 = namesSha1;
            this.configCoordinate = configCoordinate;
            this.configSha1 = configSha1;
        }
    }
}
