package dev.mcrepl.universal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NeoForge profiles for every catalogued release. The historical 1.20.1 release keeps Forge's
 * official-SRG runtime; every later release runs Mojmap names and needs no mapping artifact.
 */
final class NeoForgeProvider {
    /** Minecraft release and the representative NeoForge Loader build; the only pin source. */
    private static final String RELEASES = "META-INF/mcrepl/neoforge-stable-releases.txt";
    private static final String FORGE_MAVEN = "https://maven.minecraftforge.net/";
    private static final String LEGACY_VERSION = "1.20.1";
    /** MCPConfig declared by the pinned 1.20.1 userdev; checksum-pinned, so it is fetched directly. */
    private static final String LEGACY_CONFIG_VERSION = "1.20.1-20230612.114412";
    private static final String LEGACY_CONFIG_SHA1 = "c7d29380ddb38becad7c0819b5b325e43bca23f0";
    private static final Map<String, String> LOADERS = releases();

    private NeoForgeProvider() {}

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, String> release : LOADERS.entrySet()) {
            boolean legacy = LEGACY_VERSION.equals(release.getKey());
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "neoforge");
            row.put("minecraftVersion", release.getKey());
            row.put("loaderVersion", release.getValue());
            row.put("sourceNamespace", "mojmap");
            row.put("runtimeNamespace", legacy ? "forge-official-srg" : "mojmap");
            row.put("mappingVersion", legacy ? "official+20230612.114412" : "identity");
            row.put("mappingFormat", legacy ? "tsrg-v2-official" : "identity");
            row.put("artifact", legacy
                ? "de.oceanlabs.mcp:mcp_config:" + LEGACY_CONFIG_VERSION + "@zip" : "named identity");
            row.put("dedicatedServerLiveCertified", Boolean.valueOf(
                "1.20.1".equals(release.getKey())
                    || "1.20.2".equals(release.getKey())
                    || "1.21.4".equals(release.getKey())));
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
        if (!"mojmap".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=mojmap");
        }
        MappedSourceProvider.ProviderTarget selected = selectTarget(targetInfo, requestedVersion);
        String version = selected.version;
        boolean legacy = LEGACY_VERSION.equals(version);
        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, selected.side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        Map<String, Object> mappingReport = new LinkedHashMap<String, Object>();
        if (legacy) {
            stages.add(new MappedSourceProvider.Stage(
                "mojmap-to-official", official.namedGameJar, official.mappings));
            stages.add(legacyOfficialToSrg(official, cache, offline, refresh, mappingReport));
        } else {
            mappingReport.put("mappingFormat", "identity");
            mappingReport.put("mappingVersion", "identity");
        }
        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "neoforge");
        report.put("sourceNamespace", "mojmap");
        report.put("loaderVersion", selected.loaderVersion);
        report.put("runtimeNamespace", selected.runtimeNamespace);
        report.put("identityProof", legacy
            ? "authoritative-neoforge-version-loader-and-runtime"
            : "authoritative-neoforge-version-and-mojmap-runtime");
        report.put("mappingPipeline", legacy
            ? "mojmap->forge-official-srg" : "mojmap-identity");
        report.putAll(mappingReport);
        return new MappedSourceProvider.Resolution(official.compileClasspath, stages, report);
    }

    /** Validates the NeoForge target and returns only the official-name-to-runtime graph tail. */
    static MappedSourceProvider.RuntimeBridge runtimeFromOfficial(
        Map<String, Object> targetInfo,
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        MappedSourceProvider.ProviderTarget selected = selectTarget(targetInfo, version);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "neoforge");
        report.put("edge", "official->" + selected.runtimeNamespace);
        report.put("minecraftVersion", version);
        report.put("side", selected.side);
        report.put("loaderVersion", selected.loaderVersion);
        if (!LEGACY_VERSION.equals(version)) {
            MappedSourceProvider.RuntimeBridge mojmap = MojangProvider.officialToMojmap(
                version, selected.side, cache, offline, refresh, verbose);
            report.putAll(mojmap.report);
            report.put("provider", "neoforge");
            return new MappedSourceProvider.RuntimeBridge(mojmap.stages, report);
        }
        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, selected.side, cache, offline, refresh, verbose);
        return new MappedSourceProvider.RuntimeBridge(
            Collections.singletonList(legacyOfficialToSrg(official, cache, offline, refresh, report)),
            report);
    }

    private static MappedSourceProvider.ProviderTarget selectTarget(
        Map<String, Object> targetInfo,
        String requestedVersion) {
        MappedSourceProvider.ProviderTarget selected = MappedSourceProvider.providerTarget(
            targetInfo, "neoforge", "NeoForge", requestedVersion, true);
        String version = selected.version;
        boolean legacy = LEGACY_VERSION.equals(version);
        // Only the 1.20.1 SRG runtime depends on its Loader build; named releases are identity.
        if (legacy && !matchesLoaderVersion(version, LOADERS.get(version), selected.loaderVersion)) {
            throw new IllegalArgumentException(
                "NeoForge " + version + " profile requires Loader " + LOADERS.get(version)
                    + "; target reports " + selected.loaderVersion);
        }
        String expectedRuntime = legacy ? "forge-official-srg:" + version : "mojmap";
        if (!expectedRuntime.equals(selected.runtimeNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge " + version + " Mojmap source requires runtime namespace "
                    + expectedRuntime + "; detected " + selected.runtimeNamespace);
        }
        return selected;
    }

    private static MappedSourceProvider.Stage legacyOfficialToSrg(
        MojangProvider.Resolution official,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        Map<String, Object> report) throws Exception {
        ArtifactCache.Resolved mcp = cache.fetch(
            "neoforge", "mcp_config/" + LEGACY_CONFIG_VERSION,
            new URL(FORGE_MAVEN + "de/oceanlabs/mcp/mcp_config/" + LEGACY_CONFIG_VERSION
                + "/mcp_config-" + LEGACY_CONFIG_VERSION + ".zip"),
            "SHA-1", LEGACY_CONFIG_SHA1, ArtifactCache.MAX_ARTIFACT_BYTES,
            offline, refresh);
        String tsrg = MappingArtifacts.readText(
            mcp.file, "config/joined.tsrg", "NeoForge " + LEGACY_VERSION + " MCPConfig");
        NameMappings officialToSrg = NameMappings.parseTsrg2(
            tsrg, official.mappings.invertedClassNames());
        report.put("mappingFormat", "tsrg-v2-official");
        report.put("mappingVersion", "official+20230612.114412");
        report.put("mcpConfigCoordinate", "de.oceanlabs.mcp:mcp_config:" + LEGACY_CONFIG_VERSION + "@zip");
        report.put("mcpConfigSha256", mcp.sha256);
        report.put("srgClasses", Integer.valueOf(officialToSrg.classCount()));
        report.put("srgFields", Integer.valueOf(officialToSrg.fieldCount()));
        report.put("srgMethods", Integer.valueOf(officialToSrg.methodCount()));
        return new MappedSourceProvider.Stage(
            "official-to-neoforge-srg", official.runtimeGameJar, officialToSrg);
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

    private static Map<String, String> releases() {
        InputStream input = NeoForgeProvider.class.getClassLoader().getResourceAsStream(RELEASES);
        if (input == null) throw new IllegalStateException("built-in NeoForge release list is missing: " + RELEASES);
        Map<String, String> result = new LinkedHashMap<String, String>();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    String value = line.trim();
                    if (value.isEmpty() || value.startsWith("#")) continue;
                    String[] fields = value.split("\\s+", -1);
                    if (fields.length != 2 || !fields[0].matches("[0-9]+(?:\\.[0-9]+)*")
                        || fields[1].isEmpty()) {
                        throw new IllegalStateException("invalid NeoForge release row in " + RELEASES + ": " + value);
                    }
                    if (result.put(fields[0], fields[1]) != null) {
                        throw new IllegalStateException("duplicate NeoForge release " + fields[0]);
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return Collections.unmodifiableMap(result);
    }
}
