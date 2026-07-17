package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact old-Vanilla MCP source compiled and remapped through SRG into Mojang obfuscation. */
final class VanillaMcpProvider {
    private static final String ENGINE_VERSION = "vanilla-mcp-asm-1";
    private static final Set<String> VERSIONS = new LinkedHashSet<String>(Arrays.asList(
        "1.7.10", "1.8.9", "1.12.2", "1.13.2"));

    private VanillaMcpProvider() {}

    static boolean supportsVersion(String version) {
        return VERSIONS.contains(version);
    }

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (String version : VERSIONS) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "vanilla");
            row.put("provider", "vanilla-mcp");
            row.put("minecraftVersion", version);
            row.put("sourceNamespace", "mcp");
            row.put("runtimeNamespace", "mojang-obf:" + version + ":<side>");
            row.put("mappingPipeline", "mcp->srg->mojang-obf");
            row.put("mappingVersion", mappingVersion(version));
            row.put("mappingFormat", mappingFormat(version));
            row.put("dedicatedServerLiveCertified", Boolean.TRUE);
            row.put("clientProviderCertified", Boolean.valueOf("1.7.10".equals(version)));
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
                "the Vanilla MCP provider supports exact profiles " + VERSIONS
                    + "; requested " + version);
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
        final ForgeProvider.McpProfile mcp = ForgeProvider.resolveMcpProfile(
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

    private static String mappingVersion(String version) {
        if ("1.7.10".equals(version)) return "stable-12";
        if ("1.8.9".equals(version)) return "stable-22";
        if ("1.12.2".equals(version)) return "stable-39";
        if ("1.13.2".equals(version)) return "stable-47";
        throw new AssertionError("unsupported Vanilla MCP version " + version);
    }

    private static String mappingFormat(String version) {
        if ("1.7.10".equals(version)) return "classic-srg";
        if ("1.8.9".equals(version)) return "lzma-srg";
        return "tsrg-v1";
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
