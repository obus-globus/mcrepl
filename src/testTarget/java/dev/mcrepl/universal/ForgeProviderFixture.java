package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipFile;

/** Forge Minecraft-version mapping profiles, loader compatibility, and offline-cache proof. */
public final class ForgeProviderFixture {
    private ForgeProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        check(ForgeProvider.catalogProfiles().size() == 55, "generated Forge profile count");
        verifyAllMcpMappingBundles(cache);
        verifyProfile(cache, "1.7.10", "10.13.4.1614", "mcp", "forge-srg",
            "stable-12", "classic-srg", 1, "net/minecraft/util/MathHelper.class");
        verifyLegacyClientOverlay(cache);
        verifyProfile(cache, "1.8.9", "11.15.1.2318", "mcp", "forge-srg",
            "stable-22", "lzma-srg", 1, "net/minecraft/util/MathHelper.class");
        verifyProfile(cache, "1.12.2", "14.23.5.2859", "mcp", "forge-srg",
            "stable-39", "tsrg-v1", 1, "net/minecraft/util/math/MathHelper.class");
        verifyProfile(cache, "1.13.2", "25.0.223", "mcp", "forge-srg",
            "stable-47", "tsrg-v1", 1, "net/minecraft/util/math/MathHelper.class");
        verifyProfile(cache, "1.14.4", "28.2.26", "mojmap", "forge-srg",
            "official+20190829.143755", "tsrg-v1", 2, "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.16.5", "36.2.34", "mojmap", "forge-srg",
            "official+20210115.111550", "tsrg-v1", 2, "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.17.1", "37.1.1", "mojmap", "forge-official-srg",
            "official+20210706.113038", "tsrg-v2-official", 2,
            "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.20.1", "47.4.10", "mojmap", "forge-official-srg",
            "official+20230612.114412", "tsrg-v2-official", 2,
            "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.20.4", "49.2.0", "mojmap", "forge-official-srg",
            "official+20231207.112700", "tsrg-v2-official", 2,
            "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.20.6", "50.2.0", "mojmap", "mojmap",
            "identity", "identity", 1,
            "net/minecraft/util/Mth.class");
        verifyProfile(cache, "1.21.11", "61.1.0", "mojmap", "mojmap",
            "identity", "identity", 1,
            "net/minecraft/util/Mth.class");
        verifyProfile(cache, "26.2", "65.0.5", "mojmap", "mojmap",
            "identity", "identity", 1, "net/minecraft/util/Mth.class");

        Map<String, Object> target = target("1.7.10", "10.13.4.1614", "forge-srg:1.7.10");
        rejects(cache, target, "mojmap", null,
            "use --source-namespace=mcp", "wrong source namespace");
        rejects(cache, target, "mcp", "1.8.9",
            "target reports 1.7.10", "neighboring requested version");
        MappedSourceProvider.Resolution compatibleLoader = MappedSourceProvider.resolve(
            target("1.8.9", "11.15.1.1722", "forge-srg:1.8.9"),
            "mcp", null, cache, true, false, false);
        check("11.15.1.1722".equals(compatibleLoader.report.get("loaderVersion")),
            "target Forge build is reported");
        check("11.15.1.2318".equals(
            compatibleLoader.report.get("mappingProfileLoaderVersion")),
            "mapping provenance Forge build is reported");
        check("mapping-provenance-only".equals(
            compatibleLoader.report.get("loaderVersionPolicy")),
            "Forge loader compatibility policy");
        rejects(cache, target("1.12.2", "14.23.5.2859", "mojang-obf:1.12.2:dedicated-server"),
            "mcp", null, "expected runtime namespace forge-srg:1.12.2", "wrong runtime namespace");
        rejects(cache, target("1.20.1", "47.4.10", "forge-official-srg:1.20.1"),
            "mcp", null, "use --source-namespace=mojmap", "wrong official source namespace");
        MappedSourceProvider.Resolution loaderBound = MappedSourceProvider.resolve(
            target(null, "25.0.223", "forge-srg:unknown", "unknown"),
            "mcp", "1.13.2", cache, true, false, false);
        check("explicit-forge-version-and-runtime".equals(
            loaderBound.report.get("identityProof")), "loader-bound explicit version");
        System.out.println("Forge provider fixtures passed");
    }

    private static void verifyAllMcpMappingBundles(ArtifactCache cache) throws Exception {
        int count = 0;
        for (Map<String, Object> row : ForgeProvider.catalogProfiles()) {
            if (!"mcp".equals(row.get("sourceNamespace"))) continue;
            String version = String.valueOf(row.get("minecraftVersion"));
            ForgeProvider.McpProfile online = ForgeProvider.resolveMcpProfile(
                version, cache, false, false);
            check(online.officialToSrg.classCount() > 1_500, version + " SRG classes");
            check(online.srgToMcp.methodCount() > 5_000, version + " MCP methods");
            ForgeProvider.McpProfile offline = ForgeProvider.resolveMcpProfile(
                version, cache, true, false);
            check(online.inputKey.equals(offline.inputKey), version + " offline mapping bundle");

            String loaderVersion = String.valueOf(row.get("loaderVersion"));
            Map<String, Object> target = target(
                version, loaderVersion, "forge-srg:" + version);
            MappedSourceProvider.Resolution prepared = MappedSourceProvider.resolve(
                target, "mcp", null, cache, false, false, false);
            File compileJar = new File(String.valueOf(prepared.report.get("compileJar")));
            ZipFile zip = new ZipFile(compileJar);
            try {
                boolean hasMathHelper = zip.getEntry("net/minecraft/util/MathHelper.class") != null
                    || zip.getEntry("net/minecraft/util/math/MathHelper.class") != null;
                check(hasMathHelper, version + " MCP MathHelper class");
            } finally {
                zip.close();
            }
            MappedSourceProvider.Resolution preparedOffline = MappedSourceProvider.resolve(
                target, "mcp", null, cache, true, false, false);
            check(prepared.report.get("compileJarSha256").equals(
                preparedOffline.report.get("compileJarSha256")),
                version + " offline compile JAR");
            count++;
        }
        check(count == 15, "complete historical Forge MCP bundle count");
        System.out.println("Forge historical mapping bundles passed: " + count);
    }

    @SuppressWarnings("unchecked")
    private static void verifyLegacyClientOverlay(ArtifactCache cache) throws Exception {
        Map<String, Object> info = target("1.7.10", "10.13.4.1614", "forge-srg:1.7.10");
        ((Map<String, Object>) info.get("target")).put("distributionSide", "client");
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            info, "mcp", null, cache, false, false, false);
        CompileClasspath.validateProviderClasspath(
            online.compileClasspath, java.util.Collections.<File>emptyList());
        boolean strictConflict = false;
        try {
            CompileClasspath.validate(online.compileClasspath);
        } catch (IllegalArgumentException expected) {
            strictConflict = expected.getMessage().contains("io/netty/bootstrap/Bootstrap.class");
        }
        check(strictConflict, "official 1.7.10 Netty overlay fixture");
        File compileJar = new File(String.valueOf(online.report.get("compileJar")));
        ZipFile zip = new ZipFile(compileJar);
        try {
            check(zip.getEntry("net/minecraft/client/Minecraft.class") != null,
                "MCP client Minecraft class");
        } finally {
            zip.close();
        }
        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            info, "mcp", null, cache, true, false, false);
        check(online.report.get("compileJarSha256").equals(
            offline.report.get("compileJarSha256")), "offline 1.7.10 client compile JAR");
        System.out.println("Forge 1.7.10 client overlay passed: " + Json.encode(online.report));
    }

    private static void verifyProfile(
        ArtifactCache cache,
        String version,
        String loaderVersion,
        String sourceNamespace,
        String runtimeNamespace,
        String mappingVersion,
        String mappingFormat,
        int stageCount,
        String expectedClass) throws Exception {
        String targetRuntime = "mojmap".equals(runtimeNamespace)
            ? runtimeNamespace : runtimeNamespace + ':' + version;
        Map<String, Object> target = target(version, loaderVersion, targetRuntime);
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            target, sourceNamespace, null, cache, false, false, false);
        check(online.stages.size() == stageCount, "submission stage count");
        check("forge".equals(online.report.get("provider")), "provider");
        check(sourceNamespace.equals(online.report.get("sourceNamespace")), "source namespace");
        check(mappingVersion.equals(online.report.get("mappingVersion")), "mapping version");
        check(mappingFormat.equals(online.report.get("mappingFormat")), "mapping format");
        check((sourceNamespace + "->" + runtimeNamespace).equals(
            online.report.get("mappingPipeline")), "pipeline");
        if ("identity".equals(mappingFormat)) {
            check(((Number) online.report.get("srgClasses")).intValue() == 0, "identity classes");
        } else {
            check(((Number) online.report.get("srgClasses")).intValue() > 1_500, "SRG classes");
        }
        if ("mcp".equals(sourceNamespace)) {
            check(((Number) online.report.get("mcpMethods")).intValue() > 5_000, "MCP methods");
        }
        File compileJar = new File(String.valueOf(online.report.get("compileJar")));
        ZipFile zip = new ZipFile(compileJar);
        try {
            check(zip.getEntry(expectedClass) != null, "MCP MathHelper");
        } finally {
            zip.close();
        }

        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            target, sourceNamespace, null, cache, true, false, false);
        check(online.report.get("compileJarSha256").equals(
            offline.report.get("compileJarSha256")), "offline compile JAR");
        System.out.println("Forge provider profile passed: " + Json.encode(online.report));
    }

    private static void rejects(
        ArtifactCache cache,
        Map<String, Object> target,
        String namespace,
        String requestedVersion,
        String message,
        String label) throws Exception {
        boolean rejected = false;
        try {
            MappedSourceProvider.resolve(
                target, namespace, requestedVersion, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(message);
        }
        check(rejected, label);
    }

    private static Map<String, Object> target(
        String version,
        String loaderVersion,
        String runtimeNamespace) {
        return target(version, loaderVersion, runtimeNamespace, "authoritative");
    }

    private static Map<String, Object> target(
        String version,
        String loaderVersion,
        String runtimeNamespace,
        String confidence) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", confidence);
        target.put("loader", "forge");
        target.put("loaderVersion", loaderVersion);
        target.put("runtimeNamespace", runtimeNamespace);
        target.put("distributionSide", "dedicated-server");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
