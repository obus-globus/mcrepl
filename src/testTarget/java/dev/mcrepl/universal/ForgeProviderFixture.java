package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipFile;

/** Opt-in exact Forge 1.7.10 MCP/SRG provider and offline-cache proof. */
public final class ForgeProviderFixture {
    private ForgeProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        Map<String, Object> target = target("1.7.10", "10.13.4.1614", "forge-srg:1.7.10");

        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            target, "mcp", null, cache, false, false, false);
        check(online.stages.size() == 1, "submission stage count");
        check("forge".equals(online.report.get("provider")), "provider");
        check("stable-12".equals(online.report.get("mappingVersion")), "mapping version");
        check("mcp->forge-srg".equals(online.report.get("mappingPipeline")), "pipeline");
        check(((Number) online.report.get("srgClasses")).intValue() > 1_500, "SRG classes");
        check(((Number) online.report.get("mcpMethods")).intValue() > 5_000, "MCP methods");
        File compileJar = new File(String.valueOf(online.report.get("compileJar")));
        ZipFile zip = new ZipFile(compileJar);
        try {
            check(zip.getEntry("net/minecraft/util/MathHelper.class") != null, "MCP MathHelper");
        } finally {
            zip.close();
        }

        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            target, "mcp", null, cache, true, false, false);
        check(online.report.get("compileJarSha256").equals(
            offline.report.get("compileJarSha256")), "offline compile JAR");

        rejects(cache, target, "mojmap", null,
            "use --source-namespace=mcp", "wrong source namespace");
        rejects(cache, target, "mcp", "1.8.9",
            "target reports 1.7.10", "neighboring requested version");
        rejects(cache, target("1.7.10", "10.13.4.1558", "forge-srg:1.7.10"), "mcp", null,
            "requires Loader 10.13.4.1614", "wrong Forge build");
        rejects(cache, target("1.7.10", "10.13.4.1614", "mojang-obf:1.7.10:dedicated-server"),
            "mcp", null, "expected runtime namespace forge-srg:1.7.10", "wrong runtime namespace");
        System.out.println("Forge provider fixture passed: " + Json.encode(online.report));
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
