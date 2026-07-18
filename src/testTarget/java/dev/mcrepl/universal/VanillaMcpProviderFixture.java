package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

/** Opt-in exact old-Vanilla MCP/SRG generation, identity, and offline-cache proof. */
public final class VanillaMcpProviderFixture {
    private VanillaMcpProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        verifyAllProfiles(cache);
        verifyProfile(cache, "1.7.10", "stable-12", "classic-srg",
            "net/minecraft/util/MathHelper.class");
        verifyLegacyClientOverlay(cache);
        verifyProfile(cache, "1.8.9", "stable-22", "lzma-srg",
            "net/minecraft/util/MathHelper.class");
        verifyProfile(cache, "1.12.2", "stable-39", "tsrg-v1",
            "net/minecraft/util/math/MathHelper.class");
        verifyProfile(cache, "1.13.2", "stable-47", "tsrg-v1",
            "net/minecraft/util/math/MathHelper.class");
        verifyArtifactIdentity(cache);

        rejects(cache, target("1.7.10", "dedicated-server",
                "mojang-obf:1.7.10:dedicated-server", "authoritative"),
            "1.8.9", "target reports 1.7.10", "neighboring requested version");
        rejects(cache, target("1.12.2", "dedicated-server",
                "forge-srg:1.12.2", "authoritative"),
            null, "expected runtime namespace", "wrong runtime namespace");
        rejects(cache, target("1.16.5", "dedicated-server",
                "mojang-obf:1.16.5:dedicated-server", "authoritative"),
            null, "no exact profile", "unsupported MCP version");
        rejects(cache, target("1.8.9", "dedicated-server",
                "mojang-obf:1.8.9:dedicated-server", "unknown"),
            null, "target has no exact version or game artifact evidence", "weak target identity");
        System.out.println("Vanilla MCP provider fixtures passed");
    }

    private static void verifyAllProfiles(ArtifactCache cache) throws Exception {
        int count = 0;
        for (Map<String, Object> row : VanillaMcpProvider.catalogProfiles()) {
            String version = String.valueOf(row.get("minecraftVersion"));
            Map<String, Object> target = target(version, "dedicated-server",
                "mojang-obf:" + version + ":dedicated-server", "authoritative");
            MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
                target, "mcp", null, cache, false, false, false);
            check(online.stages.size() == 2, version + " submission stages");
            File compileJar = new File(String.valueOf(online.report.get("compileJar")));
            ZipFile zip = new ZipFile(compileJar);
            try {
                boolean hasMathHelper = zip.getEntry("net/minecraft/util/MathHelper.class") != null
                    || zip.getEntry("net/minecraft/util/math/MathHelper.class") != null;
                check(hasMathHelper, version + " MCP MathHelper class");
            } finally {
                zip.close();
            }
            MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
                target, "mcp", null, cache, true, false, false);
            check(online.report.get("compileJarSha256").equals(
                offline.report.get("compileJarSha256")), version + " offline compile JAR");
            count++;
        }
        check(count == 21, "complete Vanilla MCP profile count");
        System.out.println("Vanilla MCP exact profiles passed: " + count);
    }

    private static void verifyProfile(
        ArtifactCache cache,
        String version,
        String mappingVersion,
        String mappingFormat,
        String expectedClass) throws Exception {
        Map<String, Object> target = target(version, "dedicated-server",
            "mojang-obf:" + version + ":dedicated-server", "authoritative");
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            target, "mcp", null, cache, false, false, false);
        check(online.stages.size() == 2, "submission stage count");
        check("mcp-to-srg".equals(online.stages.get(0).name), "MCP to SRG stage");
        check("srg-to-mojang-obfuscated".equals(online.stages.get(1).name),
            "SRG to official stage");
        check("vanilla-mcp".equals(online.report.get("provider")), "provider");
        check("mcp".equals(online.report.get("sourceNamespace")), "source namespace");
        check(mappingVersion.equals(online.report.get("mappingVersion")), "mapping version");
        check(mappingFormat.equals(online.report.get("mappingFormat")), "mapping format");
        check("mcp->srg->mojang-obf".equals(online.report.get("mappingPipeline")),
            "mapping pipeline");
        check(((Number) online.report.get("srgClasses")).intValue() > 1_500, "SRG classes");
        check(((Number) online.report.get("mcpMethods")).intValue() > 5_000, "MCP methods");
        CompileClasspath.validateProviderClasspath(
            online.compileClasspath, java.util.Collections.<File>emptyList());
        assertJarEntry(new File(String.valueOf(online.report.get("compileJar"))),
            expectedClass, "MCP MathHelper");

        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            target, "mcp", null, cache, true, false, false);
        check(online.report.get("compileJarSha256").equals(
            offline.report.get("compileJarSha256")), "offline compile JAR");
        check(online.report.get("srgJarSha256").equals(
            offline.report.get("srgJarSha256")), "offline SRG JAR");
        System.out.println("Vanilla MCP provider profile passed: " + Json.encode(online.report));
    }

    private static void verifyLegacyClientOverlay(ArtifactCache cache) throws Exception {
        Map<String, Object> target = target("1.7.10", "client",
            "mojang-obf:1.7.10:client", "authoritative");
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            target, "mcp", null, cache, false, false, false);
        CompileClasspath.validateProviderClasspath(
            online.compileClasspath, java.util.Collections.<File>emptyList());
        boolean strictConflict = false;
        try {
            CompileClasspath.validate(online.compileClasspath);
        } catch (IllegalArgumentException expected) {
            strictConflict = expected.getMessage().contains("io/netty/bootstrap/Bootstrap.class");
        }
        check(strictConflict, "official 1.7.10 Netty overlay fixture");
        assertJarEntry(new File(String.valueOf(online.report.get("compileJar"))),
            "net/minecraft/client/Minecraft.class", "MCP client Minecraft class");
        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            target, "mcp", null, cache, true, false, false);
        check(online.report.get("compileJarSha256").equals(
            offline.report.get("compileJarSha256")), "offline 1.7.10 client compile JAR");
        System.out.println("Vanilla MCP 1.7.10 client overlay passed");
    }

    private static void verifyArtifactIdentity(ArtifactCache cache) throws Exception {
        MojangProvider.Distribution distribution = MojangProvider.resolveDistribution(
            "1.13.2", "dedicated-server", cache, true, false);
        Map<String, Object> info = target(null, "dedicated-server", null, "unknown");
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) info.get("target");
        List<Map<String, Object>> artifacts = new ArrayList<Map<String, Object>>();
        Map<String, Object> artifact = new LinkedHashMap<String, Object>();
        artifact.put("path", distribution.distribution.file.getCanonicalPath());
        artifacts.add(artifact);
        target.put("gameArtifacts", artifacts);
        MappedSourceProvider.Resolution resolution = MappedSourceProvider.resolve(
            info, "mcp", "1.13.2", cache, true, false, false);
        check("target-artifact-sha256".equals(resolution.report.get("identityProof")),
            "artifact-bound explicit identity");
    }

    private static void assertJarEntry(File jar, String entry, String label) throws Exception {
        ZipFile zip = new ZipFile(jar);
        try {
            check(zip.getEntry(entry) != null, label);
        } finally {
            zip.close();
        }
    }

    private static void rejects(
        ArtifactCache cache,
        Map<String, Object> target,
        String requestedVersion,
        String message,
        String label) throws Exception {
        boolean rejected = false;
        try {
            MappedSourceProvider.resolve(
                target, "mcp", requestedVersion, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(message);
        }
        check(rejected, label);
    }

    private static Map<String, Object> target(
        String version,
        String side,
        String runtimeNamespace,
        String confidence) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", confidence);
        target.put("loader", "vanilla");
        target.put("runtimeNamespace", runtimeNamespace);
        target.put("distributionSide", side);
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
