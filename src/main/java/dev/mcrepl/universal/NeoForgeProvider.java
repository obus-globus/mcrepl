package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact generated NeoForge profiles plus a dynamic Mojmap fallback for newer named runtimes. */
final class NeoForgeProvider {
    private static final String NEOFORGE_MAVEN = "https://maven.neoforged.net/releases/";
    private static final String FORGE_MAVEN = "https://maven.minecraftforge.net/";
    private static final String LEGACY_VERSION = "1.20.1";
    private static final String LEGACY_LOADER = "1.20.1-47.1.106";
    private static final String LEGACY_USERDEV_SHA1 = "0d800b9954cb6722aff058f13d651dfbf950eb0a";
    private static final String LEGACY_CONFIG =
        "de.oceanlabs.mcp:mcp_config:1.20.1-20230612.114412@zip";
    private static final String LEGACY_CONFIG_SHA1 = "c7d29380ddb38becad7c0819b5b325e43bca23f0";
    private static final Map<String, String> PROFILES = profiles();

    private NeoForgeProvider() {}

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, String> profile : PROFILES.entrySet()) {
            boolean legacy = LEGACY_VERSION.equals(profile.getKey());
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "neoforge");
            row.put("minecraftVersion", profile.getKey());
            row.put("loaderVersion", profile.getValue());
            row.put("sourceNamespace", "mojmap");
            row.put("runtimeNamespace", legacy ? "forge-official-srg" : "mojmap");
            row.put("mappingVersion", legacy ? "official+20230612.114412" : "identity");
            row.put("mappingFormat", legacy ? "tsrg-v2-official" : "identity");
            row.put("artifact", legacy ? "net.neoforged:forge:" + LEGACY_LOADER + ":userdev"
                : "named identity");
            row.put("dedicatedServerLiveCertified", Boolean.valueOf(
                "1.20.1".equals(profile.getKey())
                    || "1.20.2".equals(profile.getKey())
                    || "1.21.4".equals(profile.getKey())));
            result.add(row);
        }
        return result;
    }

    static Map<String, Object> catalogSummary() {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "neoforge");
        row.put("provider", "neoforge-mojmap");
        row.put("versionPolicy", "authoritative Mojmap target outside the pinned generated catalog");
        row.put("sourceNamespace", "mojmap");
        row.put("runtimeNamespace", "mojmap");
        row.put("availability", "runtime-conditioned");
        row.put("stableReleaseFrom", "1.20.2");
        return row;
    }

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (!"neoforge".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the NeoForge provider requires a NeoForge target");
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the NeoForge provider requires a client or dedicated-server distribution; detected side="
                    + side);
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
                "NeoForge mapped source requires an authoritative target Minecraft version");
        }
        if (!"mojmap".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=mojmap");
        }
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        String loaderVersion = string(target.get("loaderVersion"));
        String pinnedLoader = PROFILES.get(version);
        if (requiresPinnedLoaderVersion(version)
            && pinnedLoader != null
            && !matchesLoaderVersion(version, pinnedLoader, loaderVersion)) {
            throw new IllegalArgumentException(
                "NeoForge " + version + " profile requires Loader " + pinnedLoader
                    + "; target reports " + loaderVersion);
        }
        boolean legacy = LEGACY_VERSION.equals(version);
        String expectedRuntime = legacy ? "forge-official-srg:" + version : "mojmap";
        if (!expectedRuntime.equals(runtimeNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge " + version + " Mojmap source requires runtime namespace "
                    + expectedRuntime + "; detected " + runtimeNamespace);
        }

        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        Map<String, Object> mappingReport = new LinkedHashMap<String, Object>();
        if (legacy) {
            ArtifactCache.Resolved userdev = cache.fetch(
                "neoforge", "userdev/" + LEGACY_LOADER,
                new URL(NEOFORGE_MAVEN + "net/neoforged/forge/" + LEGACY_LOADER
                    + "/forge-" + LEGACY_LOADER + "-userdev.jar"),
                "SHA-1", LEGACY_USERDEV_SHA1, ArtifactCache.MAX_ARTIFACT_BYTES,
                offline, refresh);
            Map<String, Object> config = Json.decodeObject(MappingArtifacts.readText(
                userdev.file, "config.json", "NeoForge " + version + " userdev"));
            if (!LEGACY_CONFIG.equals(string(config.get("mcp")))) {
                throw new IOException("NeoForge " + version
                    + " userdev declares unexpected MCPConfig " + config.get("mcp"));
            }
            ArtifactCache.Resolved mcp = fetchMcp(cache, offline, refresh);
            String tsrg = MappingArtifacts.readText(
                mcp.file, "config/joined.tsrg", "NeoForge " + version + " MCPConfig");
            NameMappings officialToSrg = NameMappings.parseTsrg2(
                tsrg, official.mappings.invertedClassNames());
            stages.add(new MappedSourceProvider.Stage(
                "mojmap-to-official", official.namedGameJar, official.mappings));
            stages.add(new MappedSourceProvider.Stage(
                "official-to-neoforge-srg", official.runtimeGameJar, officialToSrg));
            mappingReport.put("mappingFormat", "tsrg-v2-official");
            mappingReport.put("mappingVersion", "official+20230612.114412");
            mappingReport.put("neoforgeArtifactSha256", userdev.sha256);
            mappingReport.put("mcpConfigCoordinate", LEGACY_CONFIG);
            mappingReport.put("mcpConfigSha256", mcp.sha256);
            mappingReport.put("srgClasses", Integer.valueOf(officialToSrg.classCount()));
            mappingReport.put("srgFields", Integer.valueOf(officialToSrg.fieldCount()));
            mappingReport.put("srgMethods", Integer.valueOf(officialToSrg.methodCount()));
        } else {
            stages.add(new MappedSourceProvider.Stage(
                "mojmap-identity", official.namedGameJar, NameMappings.identity()));
            mappingReport.put("mappingFormat", "identity");
            mappingReport.put("mappingVersion", "identity");
        }
        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "neoforge");
        report.put("sourceNamespace", "mojmap");
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("identityProof", legacy
            ? "authoritative-neoforge-version-loader-and-runtime"
            : "authoritative-neoforge-version-and-mojmap-runtime");
        report.put("mappingPipeline", legacy
            ? "mojmap->forge-official-srg" : "mojmap-identity");
        report.putAll(mappingReport);
        return new MappedSourceProvider.Resolution(
            new ArrayList<File>(official.compileClasspath), stages, report);
    }

    static boolean matchesLoaderVersion(
        String minecraftVersion,
        String pinnedLoaderVersion,
        String detectedLoaderVersion) {
        if (pinnedLoaderVersion.equals(detectedLoaderVersion)) return true;
        String legacyPrefix = minecraftVersion + '-';
        return pinnedLoaderVersion.startsWith(legacyPrefix)
            && pinnedLoaderVersion.substring(legacyPrefix.length()).equals(detectedLoaderVersion);
    }

    static boolean requiresPinnedLoaderVersion(String minecraftVersion) {
        return LEGACY_VERSION.equals(minecraftVersion);
    }

    private static ArtifactCache.Resolved fetchMcp(
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        String version = "1.20.1-20230612.114412";
        return cache.fetch(
            "neoforge", "mcp_config/" + version,
            new URL(FORGE_MAVEN + "de/oceanlabs/mcp/mcp_config/" + version
                + "/mcp_config-" + version + ".zip"),
            "SHA-1", LEGACY_CONFIG_SHA1, ArtifactCache.MAX_ARTIFACT_BYTES,
            offline, refresh);
    }

    private static Map<String, String> profiles() {
        Map<String, String> result = new LinkedHashMap<String, String>();
        result.put("1.20.1", "1.20.1-47.1.106");
        result.put("1.20.2", "20.2.93");
        result.put("1.20.4", "20.4.251");
        result.put("1.20.6", "20.6.139");
        result.put("1.21", "21.0.167");
        result.put("1.21.1", "21.1.240");
        result.put("1.21.3", "21.3.97");
        result.put("1.21.4", "21.4.157");
        result.put("1.21.5", "21.5.98");
        result.put("1.21.8", "21.8.54");
        result.put("1.21.10", "21.10.64");
        result.put("1.21.11", "21.11.44");
        result.put("26.1.2", "26.1.2.82");
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
