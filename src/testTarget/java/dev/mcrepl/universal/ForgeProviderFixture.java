package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipFile;

/** Opt-in exact Forge MCP/SRG generation profiles and offline-cache proof. */
public final class ForgeProviderFixture {
    private ForgeProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        verifyProfile(cache, "1.7.10", "10.13.4.1614", "stable-12",
            "classic-srg", "net/minecraft/util/MathHelper.class");
        verifyProfile(cache, "1.8.9", "11.15.1.2318", "stable-22",
            "lzma-srg", "net/minecraft/util/MathHelper.class");
        verifyProfile(cache, "1.12.2", "14.23.5.2859", "stable-39",
            "tsrg-v1", "net/minecraft/util/math/MathHelper.class");

        Map<String, Object> target = target("1.7.10", "10.13.4.1614", "forge-srg:1.7.10");
        rejects(cache, target, "mojmap", null,
            "use --source-namespace=mcp", "wrong source namespace");
        rejects(cache, target, "mcp", "1.8.9",
            "target reports 1.7.10", "neighboring requested version");
        rejects(cache, target("1.8.9", "11.15.1.1722", "forge-srg:1.8.9"), "mcp", null,
            "requires Loader 11.15.1.2318", "wrong Forge build");
        rejects(cache, target("1.12.2", "14.23.5.2859", "mojang-obf:1.12.2:dedicated-server"),
            "mcp", null, "expected runtime namespace forge-srg:1.12.2", "wrong runtime namespace");
        System.out.println("Forge provider fixtures passed");
    }

    private static void verifyProfile(
        ArtifactCache cache,
        String version,
        String loaderVersion,
        String mappingVersion,
        String mappingFormat,
        String expectedClass) throws Exception {
        Map<String, Object> target = target(version, loaderVersion, "forge-srg:" + version);
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            target, "mcp", null, cache, false, false, false);
        check(online.stages.size() == 1, "submission stage count");
        check("forge".equals(online.report.get("provider")), "provider");
        check(mappingVersion.equals(online.report.get("mappingVersion")), "mapping version");
        check(mappingFormat.equals(online.report.get("mappingFormat")), "mapping format");
        check("mcp->forge-srg".equals(online.report.get("mappingPipeline")), "pipeline");
        check(((Number) online.report.get("srgClasses")).intValue() > 1_500, "SRG classes");
        check(((Number) online.report.get("mcpMethods")).intValue() > 5_000, "MCP methods");
        File compileJar = new File(String.valueOf(online.report.get("compileJar")));
        ZipFile zip = new ZipFile(compileJar);
        try {
            check(zip.getEntry(expectedClass) != null, "MCP MathHelper");
        } finally {
            zip.close();
        }

        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            target, "mcp", null, cache, true, false, false);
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
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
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
