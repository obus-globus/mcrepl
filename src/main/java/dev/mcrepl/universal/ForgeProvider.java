package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minecraft-version-scoped Forge friendly-source providers across classic SRG and TSRG eras. */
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
            row.put("loaderVersionPolicy", "mapping-provenance-only");
            row.put("sourceNamespace", profile.sourceNamespace);
            row.put("runtimeNamespace", profile.runtimeNamespace);
            row.put("mappingVersion", profile.mappingVersion);
            row.put("mappingFormat", profile.mappingFormat);
            row.put("artifact", profile.forgeCoordinate + ':' + profile.forgeClassifier);
            boolean serverCertified = "1.7.10".equals(profile.version)
                || "1.8.9".equals(profile.version)
                || "1.12.2".equals(profile.version)
                || "1.13.2".equals(profile.version);
            row.put("dedicatedServerLiveCertified", Boolean.valueOf(serverCertified));
            row.put("clientProviderCertified", Boolean.valueOf("1.7.10".equals(profile.version)));
            result.add(row);
        }
        return result;
    }

    static boolean supportsMcpVersion(String version) {
        Profile profile = PROFILES.get(version);
        return profile != null && "mcp".equals(profile.sourceNamespace);
    }

    static String canonicalSourceNamespace(String version) {
        Profile profile = PROFILES.get(version);
        if (profile == null) {
            throw new IllegalArgumentException("the Forge provider has no exact profile for " + version);
        }
        return profile.sourceNamespace;
    }

    /** Validates the Forge target and returns only the official-name-to-runtime graph tail. */
    static MappedSourceProvider.RuntimeBridge runtimeFromOfficial(
        Map<String, Object> targetInfo,
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        TargetSelection selected = selectTarget(targetInfo, version);
        Profile profile = selected.profile;
        if ("mcp".equals(profile.sourceNamespace)) {
            MojangProvider.Distribution official = MojangProvider.resolveDistribution(
                version, selected.side, cache, offline, refresh);
            ArtifactCache.Resolved forgeArtifact = fetchForgeArtifact(
                profile, cache, offline, refresh);
            MappingSet mappings = mappings(
                profile, forgeArtifact, null, cache, offline, refresh);
            if (mappings.officialToSrg.classCount() == 0
                || mappings.officialToSrg.methodCount() == 0) {
                throw new IOException(
                    "Forge " + version + " official-to-runtime mappings are empty or incomplete");
            }
            List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
            stages.add(new MappedSourceProvider.Stage(
                "official-to-forge-srg", official.gameJar, mappings.officialToSrg));
            Map<String, Object> report = new LinkedHashMap<String, Object>();
            report.put("provider", "forge");
            report.put("edge", "official->" + profile.runtimeNamespace);
            report.put("minecraftVersion", version);
            report.put("side", selected.side);
            report.put("runtimeNamespace", selected.runtimeNamespace);
            report.put("mappingVersion", profile.mappingVersion);
            report.put("mappingFormat", profile.mappingFormat);
            report.put("forgeArtifactSha256", forgeArtifact.sha256);
            report.putAll(mappings.report);
            return new MappedSourceProvider.RuntimeBridge(stages, report);
        }
        MappedSourceProvider.Resolution canonical = resolve(
            targetInfo, profile.sourceNamespace, version, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> result = new ArrayList<MappedSourceProvider.Stage>();
        for (MappedSourceProvider.Stage stage : canonical.stages) {
            if ("official-to-forge-srg".equals(stage.name)) result.add(stage);
        }
        if (result.isEmpty()) {
            if (!"identity".equals(profile.mappingFormat)) {
                throw new IllegalArgumentException(
                    "Forge " + version + " exposes no official-to-runtime mapping edge");
            }
            Map<String, Object> target = object(targetInfo.get("target"), "target identity");
            String side = string(target.get("distributionSide"));
            MojangProvider.Resolution mojmap = MojangProvider.resolveOfficial(
                version, side, cache, offline, refresh, verbose);
            result.add(new MappedSourceProvider.Stage(
                "official-to-mojmap", mojmap.runtimeGameJar, mojmap.mappings.inverted()));
        }
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "forge");
        report.put("edge", "official->" + profile.runtimeNamespace);
        report.put("canonicalProfile", canonical.report);
        return new MappedSourceProvider.RuntimeBridge(result, report);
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
        TargetSelection selected = selectTarget(targetInfo, requestedVersion);
        String side = selected.side;
        String version = selected.version;
        Profile profile = selected.profile;
        String loaderVersion = selected.loaderVersion;
        String runtimeNamespace = selected.runtimeNamespace;
        String versionConfidence = selected.versionConfidence;
        boolean authoritativeVersion = selected.authoritativeVersion;
        boolean loaderBoundRuntime = selected.loaderBoundRuntime;
        if (!profile.sourceNamespace.equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Forge " + version + " source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=" + profile.sourceNamespace);
        }

        final MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        final MojangProvider.Resolution mojmap = "mojmap".equals(profile.sourceNamespace)
            ? MojangProvider.resolveOfficial(version, side, cache, offline, refresh, verbose) : null;
        boolean identityMappings = "identity".equals(profile.mappingFormat);
        ArtifactCache.Resolved forgeArtifact = identityMappings ? null : fetchForgeArtifact(
            profile, cache, offline, refresh);
        final MappingSet mappings = mappings(
            profile, forgeArtifact,
            mojmap == null ? null : mojmap.mappings.invertedClassNames(),
            cache, offline, refresh);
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
        report.put("mappingProfileLoaderVersion", profile.loaderVersion);
        report.put("loaderVersionPolicy", "mapping-provenance-only");
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("identityProof", authoritativeVersion
            && !loaderBoundRuntime ? "authoritative-forge-version-and-runtime"
            : "explicit-forge-version-and-runtime");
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
        if (forgeArtifact != null) report.put("forgeArtifactSha256", forgeArtifact.sha256);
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
        String inputKey = (forgeArtifact == null ? "identity" : forgeArtifact.sha256)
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
        addLzmaMcp(profiles, "1.8", "11.14.4.1563",
            "1.8-11.14.4.1563", "ea2ecd939c063e753552364a2171efb7704e94a7",
            "stable-18", "mcp_stable", "18-1.8",
            "b4c57853225831eeb24a07f27b3bc98e4100c4d5");
        addLzmaMcp(profiles, "1.8.8", "11.15.0.1655",
            "1.8.8-11.15.0.1655", "b08fd9c7e0a3a3e12099011208126070de219dab",
            "stable-20", "mcp_stable", "20-1.8.8",
            "0ceb1bd803b9d9056c5fa3c543463f68bf26f2b0");
        add(profiles, new Profile(
            "1.8.9", "11.15.1.2318", "mcp", "forge-srg",
            "stable-22", "lzma-srg",
            "1.8.9-11.15.1.2318-1.8.9", "universal",
            "beda619c465af293e63952dd573c137c17c0a4cd",
            "mcp_stable",
            "de.oceanlabs.mcp:mcp_stable:22-1.8.9",
            "a0ac11737e5e8100f91c65b66da02b1fbbf08809", null, null));
        addLzmaMcp(profiles, "1.9", "12.16.1.1887",
            "1.9-12.16.1.1887", "2fb97de2462a3fbff35ad8de3cb82e075357b65a",
            "stable-24", "mcp_stable", "24-1.9",
            "9086f46ee1182c83c2bde2c4d1f92a75c362e5e6");
        addLzmaMcp(profiles, "1.9.4", "12.17.0.2317",
            "1.9.4-12.17.0.2317-1.9.4", "c6ad3066d8a6ec4011a32c17787e1440de618857",
            "stable-26", "mcp_stable", "26-1.9.4",
            "0bd9b35ac48f238e27737d049e26d739cb48f385");
        addLzmaMcp(profiles, "1.10.2", "12.18.3.2511",
            "1.10.2-12.18.3.2511", "7560ca0432084f1b34d8b355371ba5889000544a",
            "stable-29", "mcp_stable", "29-1.10.2",
            "4b5478748d19d0130dc1dd8c21e362d1b51f8d0a");
        addLzmaMcp(profiles, "1.11", "13.19.1.2189",
            "1.11-13.19.1.2189", "c390949fbb97f48e706ca8bf1c4bbe2e35a72898",
            "stable-32", "mcp_stable", "32-1.11",
            "d5bfcd5c4adef78e3c797fd356b5dee3d2ed08d2");
        addLzmaMcp(profiles, "1.11.2", "13.20.1.2588",
            "1.11.2-13.20.1.2588", "acd5d24c3f58590b6a9da6e0e2aa14bd6dcc5166",
            "stable-32", "mcp_stable", "32-1.11",
            "d5bfcd5c4adef78e3c797fd356b5dee3d2ed08d2");
        addLzmaMcp(profiles, "1.12", "14.21.1.2387",
            "1.12-14.21.1.2387", "9f33fece8221e20d9165e9e1d378494511ce9d06",
            "stable-39", "mcp_stable", "39-1.12",
            "eead02d7aea31dcd0e2080cac702720a0b979a6e");
        addLzmaMcp(profiles, "1.12.1", "14.22.1.2478",
            "1.12.1-14.22.1.2478", "4d35c6fe3d50398a8cb84856656ffa7243ba3edf",
            "stable-39", "mcp_stable", "39-1.12",
            "eead02d7aea31dcd0e2080cac702720a0b979a6e");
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
        addTsrgMcp(profiles, "1.14.2", "26.0.63",
            "1.14.2-26.0.63", "9101d411bcb58a620cf04f28e81d971b68457984",
            "stable-53", "mcp_stable", "53-1.14.2",
            "de2f49c0071fb848201976110dc22609c5b5059a",
            "de.oceanlabs.mcp:mcp_config:1.14.2-20190603.175704@zip",
            "f38135cad3008e7adee758203ce1213448b00f2a");
        addTsrgMcp(profiles, "1.14.3", "27.0.60",
            "1.14.3-27.0.60", "82158ab2b8ef097d6ba50a400d31d24e61898eef",
            "stable-56", "mcp_stable", "56-1.14.3",
            "581021516596c159397815b0568b19dbce0f5890",
            "de.oceanlabs.mcp:mcp_config:1.14.3-20190624.152911@zip",
            "f6dbabae3e7ee353a584b84a9575d627d2813738");
        addMojmapTsrg1(profiles, "1.14.4", "28.2.26",
            "1.14.4-28.2.26", "61be4e3b917725cd19f0dcca17fa2ac8b0985b2c",
            "de.oceanlabs.mcp:mcp_config:1.14.4-20190829.143755@zip", "1646ace86633cd91206fdba2e460a12a19e32505");
        addMojmapTsrg1(profiles, "1.15", "29.0.4",
            "1.15-29.0.4", "e3fa007538f574205ee1080d5a86fadd78569d0d",
            "de.oceanlabs.mcp:mcp_config:1.15-20191212.203412@zip", "4b19d38ec85d9b3b77173dcb155e23f9de15342b");
        addMojmapTsrg1(profiles, "1.15.1", "30.0.51",
            "1.15.1-30.0.51", "2e22a0bb393c982503f87f75cb0552a16a1f33b6",
            "de.oceanlabs.mcp:mcp_config:1.15.1-20191217.105819@zip", "cbbbd04f51748d2e80f8414da66081f6855910c1");
        addMojmapTsrg1(profiles, "1.15.2", "31.2.57",
            "1.15.2-31.2.57", "624e59476cea57927ec6a8a6c016b3d64a49c47b",
            "de.oceanlabs.mcp:mcp_config:1.15.2-20200515.085601@zip", "5711d9b33408935d4484078dd1985c59de875ab6");
        addMojmapTsrg1(profiles, "1.16.1", "32.0.108",
            "1.16.1-32.0.108", "0e1068dcec6d493d27b65bcd6b9aef29a4cacff0",
            "de.oceanlabs.mcp:mcp_config:1.16.1-20200625.160719@zip", "1b690668f83fb7f840017deccbe62e4ca82a7c0c");
        addMojmapTsrg1(profiles, "1.16.2", "33.0.61",
            "1.16.2-33.0.61", "ea81f441cd87c8384dbeac57de4f552e9df73061",
            "de.oceanlabs.mcp:mcp_config:1.16.2-20200812.004259@zip", "94ee233f211ed5e18ac9cfcf768b3fe176f79691");
        addMojmapTsrg1(profiles, "1.16.3", "34.1.0",
            "1.16.3-34.1.0", "06a8f82facaae74044287ef2a95325da17a9260d",
            "de.oceanlabs.mcp:mcp_config:1.16.3-20200911.084530@zip", "04d0077ffde6e095dbcc670978aaa5a236d30f17");
        addMojmapTsrg1(profiles, "1.16.4", "35.1.4",
            "1.16.4-35.1.4", "2404cd932717c55fdf0cb9c6cc7ee2de07860ee9",
            "de.oceanlabs.mcp:mcp_config:1.16.4-20201102.104115@zip", "3a139e9c6864d75790c97d014d460c77977040cd");
        addMojmapTsrg1(profiles, "1.16.5", "36.2.34",
            "1.16.5-36.2.34", "136d61b9d9b72cedffd65f449cf66d03d99461c0",
            "de.oceanlabs.mcp:mcp_config:1.16.5-20210115.111550@zip", "a81464c686be42933aacac7898f8c0d50edccf51");
        addModern(profiles, "1.17.1", "37.1.1",
            "1.17.1-37.1.1", "8a3737f27c7ee39773f6fbd224000aba780319a9",
            "de.oceanlabs.mcp:mcp_config:1.17.1-20210706.113038@zip", "167aca7986a92c1cc87ad5d7d9588983f2e81f5e");
        addModern(profiles, "1.18", "38.0.17",
            "1.18-38.0.17", "5a4d7eefb3c0005dc81ef1f49964830be4b95907",
            "de.oceanlabs.mcp:mcp_config:1.18-20211130.085255@zip", "0630d060655ca299c90cf22208ccf02507800ae2");
        addModern(profiles, "1.18.1", "39.1.0",
            "1.18.1-39.1.0", "2699ba89e8d577cc942043042da57b89451f56d5",
            "de.oceanlabs.mcp:mcp_config:1.18.1-20211210.034407@zip", "dcc5145a9968a465a348a6765c96d390650bdcc9");
        addModern(profiles, "1.18.2", "40.3.0",
            "1.18.2-40.3.0", "0094dc1b8204e1a334dfb770d49648d9d3e6023b",
            "de.oceanlabs.mcp:mcp_config:1.18.2-20220404.173914@zip", "ce7571bb8b3367a0368e4b94f6a182e1b523bb4a");
        addModern(profiles, "1.19", "41.1.0",
            "1.19-41.1.0", "25913a05400af7840eb860fb6af991e7d3d2f3d3",
            "de.oceanlabs.mcp:mcp_config:1.19-20220607.102129@zip", "edaf7ebc143528e15720b7990fc9952489bcb040");
        addModern(profiles, "1.19.1", "42.0.9",
            "1.19.1-42.0.9", "1f4ec792fe8b97231e95d6b66b0f83f396a0af8e",
            "de.oceanlabs.mcp:mcp_config:1.19.1-20220727.212338@zip", "918e3b593370b0a8842f3d4d4b4657999171f000");
        addModern(profiles, "1.19.2", "43.5.0",
            "1.19.2-43.5.0", "0f7562cd7dac544d2ea40be1f0aa35e9114d63bd",
            "de.oceanlabs.mcp:mcp_config:1.19.2-20220805.130853@zip", "f825e1ca07c31b1b3046fc459ba8823eed535818");
        addModern(profiles, "1.19.3", "44.1.0",
            "1.19.3-44.1.0", "2196f7a22ac3ae037bd7a5f0ca77c3712a814b9f",
            "de.oceanlabs.mcp:mcp_config:1.19.3-20221207.122022@zip", "b621f357dfe08655e75a99219a1bc87263779212");
        addModern(profiles, "1.19.4", "45.4.0",
            "1.19.4-45.4.0", "9e188761f04d38a547f44535c13dcfaaa85d06f2",
            "de.oceanlabs.mcp:mcp_config:1.19.4-20230314.122934@zip", "ec1124a8985a183739a3b084030cb7ec461ee9d3");
        addModern(profiles, "1.20", "46.0.14",
            "1.20-46.0.14", "2a3c8aeef8c350c69abee79f0c269081469b921e",
            "de.oceanlabs.mcp:mcp_config:1.20-20230608.053357@zip", "f53fa90dce55181036f0efda49ac6cf051c86514");
        addModern(profiles, "1.20.1", "47.4.10",
            "1.20.1-47.4.10", "617d361d0523d2c2dbed4090751019d632370fee",
            "de.oceanlabs.mcp:mcp_config:1.20.1-20230612.114412@zip", "c7d29380ddb38becad7c0819b5b325e43bca23f0");
        addModern(profiles, "1.20.2", "48.1.0",
            "1.20.2-48.1.0", "6f6300b5a39f131879ed2765aebe9cb3c7403b3d",
            "de.oceanlabs.mcp:mcp_config:1.20.2-20230921.100330@zip", "30705bf178904457e2105af20ed43a651a4515f1");
        addModern(profiles, "1.20.3", "49.0.2",
            "1.20.3-49.0.2", "a5c276a9fee3b141d55b5739c8c0690833c45304",
            "de.oceanlabs.mcp:mcp_config:1.20.3-20231205.124940@zip", "e8db71f875ee7602cf05c1c955c4d998cf005ea9");
        addModern(profiles, "1.20.4", "49.2.0",
            "1.20.4-49.2.0", "076b1f5083cf1939dd385000486fa5a08f064313",
            "de.oceanlabs.mcp:mcp_config:1.20.4-20231207.112700@zip", "55d51be7dba2ea898d2213e4312f29f76a8788c6");
        // Forge 50 switched production runtimes to Mojmap. MCPConfig remains a development
        // artifact, but submissions for these targets must not be remapped back to SRG names.
        addIdentity(profiles, "1.20.6", "50.2.0", "1.20.6-50.2.0");
        addIdentity(profiles, "1.21", "51.0.33", "1.21-51.0.33");
        addIdentity(profiles, "1.21.1", "52.1.0", "1.21.1-52.1.0");
        addIdentity(profiles, "1.21.3", "53.1.0", "1.21.3-53.1.0");
        addIdentity(profiles, "1.21.4", "54.1.14", "1.21.4-54.1.14");
        addIdentity(profiles, "1.21.5", "55.1.0", "1.21.5-55.1.0");
        addIdentity(profiles, "1.21.6", "56.0.9", "1.21.6-56.0.9");
        addIdentity(profiles, "1.21.7", "57.0.3", "1.21.7-57.0.3");
        addIdentity(profiles, "1.21.8", "58.1.0", "1.21.8-58.1.0");
        addIdentity(profiles, "1.21.9", "59.0.5", "1.21.9-59.0.5");
        addIdentity(profiles, "1.21.10", "60.1.0", "1.21.10-60.1.0");
        addIdentity(profiles, "1.21.11", "61.1.0", "1.21.11-61.1.0");
        addIdentity(profiles, "26.1", "62.0.9", "26.1-62.0.9");
        addIdentity(profiles, "26.1.1", "63.0.2", "26.1.1-63.0.2");
        addIdentity(profiles, "26.1.2", "64.0.11", "26.1.2-64.0.11");
        addIdentity(profiles, "26.2", "65.0.5", "26.2-65.0.5");
        addIdentity(profiles, "26.3", "66.0.8", "26.3-66.0.8");
        return profiles;
    }

    private static void addLzmaMcp(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate,
        String forgeSha1,
        String mappingVersion,
        String namesArtifact,
        String namesVersion,
        String namesSha1) {
        add(profiles, new Profile(
            version, loaderVersion, "mcp", "forge-srg", mappingVersion, "lzma-srg",
            forgeCoordinate, "universal", forgeSha1, namesArtifact,
            "de.oceanlabs.mcp:" + namesArtifact + ':' + namesVersion,
            namesSha1, null, null));
    }

    private static void addTsrgMcp(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate,
        String forgeSha1,
        String mappingVersion,
        String namesArtifact,
        String namesVersion,
        String namesSha1,
        String configCoordinate,
        String configSha1) {
        add(profiles, new Profile(
            version, loaderVersion, "mcp", "forge-srg", mappingVersion, "tsrg-v1",
            forgeCoordinate, "userdev", forgeSha1, namesArtifact,
            "de.oceanlabs.mcp:" + namesArtifact + ':' + namesVersion,
            namesSha1, configCoordinate, configSha1));
    }

    private static void addModern(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate,
        String forgeSha1,
        String configCoordinate,
        String configSha1) {
        addMojmapProfile(profiles, version, loaderVersion, forgeCoordinate, forgeSha1,
            configCoordinate, configSha1, "forge-official-srg", "tsrg-v2-official");
    }

    private static void addMojmapTsrg1(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate,
        String forgeSha1,
        String configCoordinate,
        String configSha1) {
        addMojmapProfile(profiles, version, loaderVersion, forgeCoordinate, forgeSha1,
            configCoordinate, configSha1, "forge-srg", "tsrg-v1");
    }

    private static void addMojmapProfile(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate,
        String forgeSha1,
        String configCoordinate,
        String configSha1,
        String runtimeNamespace,
        String mappingFormat) {
        int at = configCoordinate.indexOf('@');
        int versionSeparator = configCoordinate.indexOf(version + '-');
        String mappingVersion = "official+" + configCoordinate.substring(
            versionSeparator + version.length() + 1, at);
        add(profiles, new Profile(
            version, loaderVersion, "mojmap", runtimeNamespace,
            mappingVersion, mappingFormat, forgeCoordinate, "userdev", forgeSha1,
            null, null, null, configCoordinate, configSha1));
    }

    private static void addIdentity(
        Map<String, Profile> profiles,
        String version,
        String loaderVersion,
        String forgeCoordinate) {
        add(profiles, new Profile(
            version, loaderVersion, "mojmap", "mojmap", "identity", "identity",
            forgeCoordinate, "userdev", null, null, null, null, null, null));
    }

    private static void add(Map<String, Profile> profiles, Profile profile) {
        if (profiles.put(profile.version, profile) != null) {
            throw new AssertionError("duplicate Forge profile " + profile.version);
        }
    }

    static Map<String, String> parseNameCsv(String text, String label) {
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

    private static TargetSelection selectTarget(
        Map<String, Object> targetInfo,
        String requestedVersion) {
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
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        String expectedRuntime = "mojmap".equals(profile.runtimeNamespace)
            ? "mojmap" : profile.runtimeNamespace + ':' + version;
        boolean loaderBoundRuntime = (profile.runtimeNamespace + ":unknown").equals(runtimeNamespace)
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
        return new TargetSelection(
            side, version, profile, string(target.get("loaderVersion")), runtimeNamespace,
            versionConfidence, authoritativeVersion, loaderBoundRuntime);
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

    private static final class TargetSelection {
        final String side;
        final String version;
        final Profile profile;
        final String loaderVersion;
        final String runtimeNamespace;
        final String versionConfidence;
        final boolean authoritativeVersion;
        final boolean loaderBoundRuntime;

        TargetSelection(
            String side,
            String version,
            Profile profile,
            String loaderVersion,
            String runtimeNamespace,
            String versionConfidence,
            boolean authoritativeVersion,
            boolean loaderBoundRuntime) {
            this.side = side;
            this.version = version;
            this.profile = profile;
            this.loaderVersion = loaderVersion;
            this.runtimeNamespace = runtimeNamespace;
            this.versionConfidence = versionConfidence;
            this.authoritativeVersion = authoritativeVersion;
            this.loaderBoundRuntime = loaderBoundRuntime;
        }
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
