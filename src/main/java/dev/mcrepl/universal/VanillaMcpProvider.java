package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact old-Vanilla MCP source compiled and remapped through SRG into Mojang obfuscation. */
final class VanillaMcpProvider {
    private static final String ENGINE_VERSION = "vanilla-mcp-asm-1";
    private static final String MCP_MAVEN = "https://maven.minecraftforge.net/de/oceanlabs/mcp/";
    private static final Map<String, DirectProfile> DIRECT_PROFILES = directProfiles();

    private VanillaMcpProvider() {}

    /** Builds MCP source names through Mojang official names without binding to a runtime loader. */
    static MappedSourceProvider.Resolution resolvePortable(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("loader", "vanilla");
        target.put("distributionSide", side);
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("runtimeNamespace", MojangProvider.runtimeNamespace(version, side));
        target.put("gameArtifacts", new ArrayList<Object>());
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return resolve(info, version, cache, offline, refresh, verbose);
    }

    static boolean supportsVersion(String version) {
        return ForgeProvider.supportsMcpVersion(version) || DIRECT_PROFILES.containsKey(version);
    }

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> forge : ForgeProvider.catalogProfiles()) {
            if (!"mcp".equals(forge.get("sourceNamespace"))) continue;
            String version = String.valueOf(forge.get("minecraftVersion"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "vanilla");
            row.put("loaderVersion", null);
            row.put("provider", "vanilla-mcp");
            row.put("minecraftVersion", version);
            row.put("sourceNamespace", "mcp");
            row.put("runtimeNamespace", "mojang-obf:" + version + ":<side>");
            row.put("mappingPipeline", "mcp->srg->mojang-obf");
            row.put("mappingVersion", forge.get("mappingVersion"));
            row.put("mappingFormat", forge.get("mappingFormat"));
            boolean serverCertified = "1.7.10".equals(version)
                || "1.8.9".equals(version)
                || "1.12.2".equals(version)
                || "1.13.2".equals(version);
            row.put("dedicatedServerLiveCertified", Boolean.valueOf(serverCertified));
            row.put("clientProviderCertified", Boolean.valueOf("1.7.10".equals(version)));
            result.add(row);
        }
        for (DirectProfile direct : DIRECT_PROFILES.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "vanilla");
            row.put("loaderVersion", null);
            row.put("provider", "vanilla-mcp");
            row.put("minecraftVersion", direct.version);
            row.put("sourceNamespace", "mcp");
            row.put("runtimeNamespace", "mojang-obf:" + direct.version + ":<side>");
            row.put("mappingPipeline", "mcp->srg->mojang-obf");
            row.put("mappingVersion", direct.mappingVersion);
            row.put("mappingFormat", direct.mappingFormat);
            row.put("dedicatedServerLiveCertified", Boolean.FALSE);
            row.put("clientProviderCertified", Boolean.FALSE);
            result.add(row);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        Object rawTarget = targetInfo.get("target");
        if (!(rawTarget instanceof Map)) {
            throw new IllegalArgumentException("target identity is absent or invalid");
        }
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        if (!"vanilla".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the Vanilla MCP provider requires a Vanilla target");
        }
        final String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Vanilla MCP provider requires a client or dedicated-server distribution; detected side="
                    + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        final String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        if (!supportsVersion(version)) {
            throw new IllegalArgumentException(
                "the Vanilla MCP provider has no exact profile for " + version);
        }
        final String expectedRuntime = MojangProvider.runtimeNamespace(version, side);
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (runtimeNamespace != null && !expectedRuntime.equals(runtimeNamespace)) {
            throw new IllegalArgumentException(
                "Vanilla " + version + " provider expected runtime namespace " + expectedRuntime
                    + "; detected " + runtimeNamespace);
        }

        final MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        final ForgeProvider.McpProfile mcp = resolveMcpProfile(
            version, cache, offline, refresh);
        final String gameSha256 = ArtifactCache.sha256(official.gameJar);
        String identityProof = MojangProvider.verifyTargetArtifact(
            target, version, side, official.distribution.sha256, gameSha256);

        String srgKey = ENGINE_VERSION + "\nsrg\n" + version + '\n' + side + '\n'
            + gameSha256 + '\n' + mcp.inputKey;
        final File srgJar = cache.prepared(srgKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Vanilla " + version + ' ' + side
                        + " SRG intermediate JAR");
                }
                MojangProvider.remapJar(
                    official.gameJar,
                    output,
                    mcp.officialToSrg.namedToObfuscated(
                        ClassHierarchy.fromJar(official.gameJar)));
            }
        });
        final String srgSha256 = ArtifactCache.sha256(srgJar);
        String mcpKey = ENGINE_VERSION + "\nmcp\n" + version + '\n' + side + '\n'
            + srgSha256 + '\n' + mcp.inputKey;
        final File compileJar = cache.prepared(mcpKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Vanilla " + version + ' ' + side
                        + " MCP compile JAR");
                }
                MojangProvider.remapJar(
                    srgJar,
                    output,
                    mcp.srgToMcp.namedToObfuscated(ClassHierarchy.fromJar(srgJar)));
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(compileJar);
        compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "mcp-to-srg", compileJar, mcp.srgToMcp.inverted()));
        stages.add(new MappedSourceProvider.Stage(
            "srg-to-mojang-obfuscated", srgJar, mcp.officialToSrg.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "vanilla-mcp");
        report.put("sourceNamespace", "mcp");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("runtimeNamespace", expectedRuntime);
        report.put("identityProof", identityProof);
        report.put("mappingPipeline", "mcp->srg->mojang-obf");
        report.put("mappingFormat", mcp.mappingFormat);
        report.put("mappingVersion", mcp.mappingVersion);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", gameSha256);
        report.put("mappingBundleCoordinate", mcp.forgeCoordinate);
        report.put("mappingBundleClassifier", mcp.forgeClassifier);
        report.put("mappingBundleSha256", mcp.forgeArtifactSha256);
        report.putAll(mcp.report);
        report.put("srgClasses", Integer.valueOf(mcp.officialToSrg.classCount()));
        report.put("srgFields", Integer.valueOf(mcp.officialToSrg.fieldCount()));
        report.put("srgMethods", Integer.valueOf(mcp.officialToSrg.methodCount()));
        report.put("mcpFields", Integer.valueOf(mcp.srgToMcp.fieldCount()));
        report.put("mcpMethods", Integer.valueOf(mcp.srgToMcp.methodCount()));
        report.put("compileInput", "verified-mojang-distribution-unpatched");
        report.put("srgJar", srgJar.getCanonicalPath());
        report.put("srgJarSha256", srgSha256);
        report.put("compileJar", compileJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(compileJar));
        report.put("libraryCount", Integer.valueOf(official.libraries.size()));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    private static ForgeProvider.McpProfile resolveMcpProfile(
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        if (ForgeProvider.supportsMcpVersion(version)) {
            return ForgeProvider.resolveMcpProfile(version, cache, offline, refresh);
        }
        DirectProfile profile = DIRECT_PROFILES.get(version);
        if (profile == null) throw new IllegalArgumentException("no exact Vanilla MCP profile for " + version);
        ArtifactCache.Resolved srg = cache.fetch(
            "vanilla-mcp", "srg/" + profile.version,
            new URL(profile.srgUrl), "SHA-1", profile.srgSha1,
            ArtifactCache.MAX_ARTIFACT_BYTES, offline, refresh);
        ArtifactCache.Resolved names = cache.fetch(
            "vanilla-mcp", profile.namesArtifact + '/' + profile.namesVersion,
            new URL(MCP_MAVEN + profile.namesArtifact + '/' + profile.namesVersion + '/'
                + profile.namesArtifact + '-' + profile.namesVersion + ".zip"),
            "SHA-1", profile.namesSha1, ArtifactCache.MAX_ARTIFACT_BYTES,
            offline, refresh);
        String srgText = MappingArtifacts.readText(
            srg.file, profile.srgEntry, "Vanilla " + version + " MCP SRG");
        NameMappings officialToSrg = "tsrg-v1".equals(profile.mappingFormat)
            ? NameMappings.parseTsrg(srgText) : NameMappings.parseSrg(srgText);
        String methodsCsv = MappingArtifacts.readText(
            names.file, "methods.csv", "Vanilla " + version + " MCP names");
        String fieldsCsv = MappingArtifacts.readText(
            names.file, "fields.csv", "Vanilla " + version + " MCP names");
        NameMappings srgToMcp = officialToSrg.targetRenameOverlay(
            ForgeProvider.parseNameCsv(methodsCsv, "methods.csv"),
            ForgeProvider.parseNameCsv(fieldsCsv, "fields.csv"));
        if (officialToSrg.classCount() == 0 || officialToSrg.methodCount() == 0
            || srgToMcp.methodCount() == 0) {
            throw new IOException("Vanilla MCP " + version + " direct mappings are incomplete");
        }
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("mcpSrgCoordinate", profile.srgCoordinate);
        report.put("mcpSrgSha256", srg.sha256);
        report.put("mcpNamesCoordinate", "de.oceanlabs.mcp:" + profile.namesArtifact
            + ':' + profile.namesVersion);
        report.put("mcpNamesSha256", names.sha256);
        return new ForgeProvider.McpProfile(
            version, profile.mappingVersion, profile.mappingFormat,
            profile.srgCoordinate, "zip", srg.sha256,
            officialToSrg, srgToMcp, srg.sha256 + '\n' + names.sha256, report);
    }

    private static Map<String, DirectProfile> directProfiles() {
        Map<String, DirectProfile> profiles = new LinkedHashMap<String, DirectProfile>();
        add(profiles, new DirectProfile(
            "1.14.1", "stable-51", "tsrg-v1",
            "de.oceanlabs.mcp:mcp_config:1.14.1-20190603.175704@zip",
            MCP_MAVEN + "mcp_config/1.14.1-20190603.175704/mcp_config-1.14.1-20190603.175704.zip",
            "config/joined.tsrg", "69dad0b482b373bd969c813d8643ac8c444d86fc",
            "mcp_stable", "51-1.14.1", "6cd7691b93c117dbed1950f988a4f4b0dbce0ec1"));
        add(profiles, new DirectProfile(
            "1.14", "stable-49", "tsrg-v1",
            "de.oceanlabs.mcp:mcp_config:1.14-20190523.154634@zip",
            MCP_MAVEN + "mcp_config/1.14-20190523.154634/mcp_config-1.14-20190523.154634.zip",
            "config/joined.tsrg", "d494ca1d8a631fe3f0810a9ea3e7aa320bf4e0a5",
            "mcp_stable", "49-1.14", "2b01797bf70004c17dd4f9ce70ac63c225148d2f"));
        add(profiles, new DirectProfile(
            "1.13.1", "stable-45", "tsrg-v1",
            "de.oceanlabs.mcp:mcp_config:1.13.1-20180929.143449@zip",
            MCP_MAVEN + "mcp_config/1.13.1-20180929.143449/mcp_config-1.13.1-20180929.143449.zip",
            "config/joined.tsrg", "8934316bf2d68981a227a87b7a37ac118aa2fa98",
            "mcp_stable", "45-1.13.1", "fa007b2741b9a96acebd11591e1aff1c3fecb546"));
        add(profiles, new DirectProfile(
            "1.13", "stable-43", "tsrg-v1",
            "de.oceanlabs.mcp:mcp_config:1.13-2018.09.12.04.11.00@zip",
            MCP_MAVEN + "mcp_config/1.13-2018.09.12.04.11.00/mcp_config-1.13-2018.09.12.04.11.00.zip",
            "config/joined.tsrg", "422fb879e714f4104b5550d31d885c5999807e19",
            "mcp_stable", "43-1.13", "41f71638b6af0967e6214c7a45e313f9023627cf"));
        add(profiles, new DirectProfile(
            "1.11.1", "stable-32", "classic-srg",
            "de.oceanlabs.mcp:mcp:1.11.1:srg",
            MCP_MAVEN + "mcp/1.11.1/mcp-1.11.1-srg.zip", "joined.srg",
            "f8113236df8a2cfc9c9a9e7eb2eb5e14a68b9ea0",
            "mcp_stable", "32-1.11", "d5bfcd5c4adef78e3c797fd356b5dee3d2ed08d2"));
        add(profiles, new DirectProfile(
            "1.9.2", "stable-24", "classic-srg",
            "de.oceanlabs.mcp:mcp:1.9.2:srg",
            MCP_MAVEN + "mcp/1.9.2/mcp-1.9.2-srg.zip", "joined.srg",
            "cce13a875638bc039e3d23c0300a94dc7837f98e",
            "mcp_stable", "24-1.9", "9086f46ee1182c83c2bde2c4d1f92a75c362e5e6"));
        return profiles;
    }

    private static void add(Map<String, DirectProfile> profiles, DirectProfile profile) {
        if (profiles.put(profile.version, profile) != null) {
            throw new AssertionError("duplicate Vanilla MCP profile " + profile.version);
        }
    }

    private static final class DirectProfile {
        final String version;
        final String mappingVersion;
        final String mappingFormat;
        final String srgCoordinate;
        final String srgUrl;
        final String srgEntry;
        final String srgSha1;
        final String namesArtifact;
        final String namesVersion;
        final String namesSha1;

        DirectProfile(
            String version,
            String mappingVersion,
            String mappingFormat,
            String srgCoordinate,
            String srgUrl,
            String srgEntry,
            String srgSha1,
            String namesArtifact,
            String namesVersion,
            String namesSha1) {
            this.version = version;
            this.mappingVersion = mappingVersion;
            this.mappingFormat = mappingFormat;
            this.srgCoordinate = srgCoordinate;
            this.srgUrl = srgUrl;
            this.srgEntry = srgEntry;
            this.srgSha1 = srgSha1;
            this.namesArtifact = namesArtifact;
            this.namesVersion = namesVersion;
            this.namesSha1 = namesSha1;
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
