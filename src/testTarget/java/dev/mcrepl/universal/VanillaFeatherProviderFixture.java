package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

/** Exact Vanilla Feather/Calamus generation, remapping, and offline-cache proof. */
public final class VanillaFeatherProviderFixture {
    private VanillaFeatherProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        int count = 0;
        for (Map<String, Object> row : VanillaFeatherProvider.catalogProfiles()) {
            String version = String.valueOf(row.get("minecraftVersion"));
            Map<String, Object> target = target(version, "dedicated-server",
                "mojang-obf:" + version + ":dedicated-server");
            MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
                target, "feather", null, cache, false, false, false);
            check(online.stages.size() == 2, version + " submission stages");
            check("feather-to-calamus".equals(online.stages.get(0).name),
                version + " Feather stage");
            check("calamus-to-mojang-obfuscated".equals(online.stages.get(1).name),
                version + " Calamus stage");
            check("vanilla-feather".equals(online.report.get("provider")),
                version + " provider");
            check(((Number) online.report.get("calamusClasses")).intValue() > 1_000,
                version + " Calamus classes");
            check(((Number) online.report.get("featherMethods")).intValue() > 4_000,
                version + " Feather methods");
            File compileJar = new File(String.valueOf(online.report.get("compileJar")));
            ZipFile zip = new ZipFile(compileJar);
            try {
                check(zip.getEntry("net/minecraft/util/math/MathHelper.class") != null,
                    version + " Feather MathHelper class");
            } finally {
                zip.close();
            }
            CompileClasspath.validateProviderClasspath(
                online.compileClasspath, java.util.Collections.<File>emptyList());
            MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
                target, "feather", null, cache, true, false, false);
            check(online.report.get("compileJarSha256").equals(
                offline.report.get("compileJarSha256")), version + " offline compile JAR");
            check(online.report.get("intermediaryJarSha256").equals(
                offline.report.get("intermediaryJarSha256")), version + " offline Calamus JAR");
            count++;
        }
        check(count == 11, "complete Vanilla Feather profile count");
        verifyArtifactIdentity(cache);

        rejects(cache, target("1.9.1", "dedicated-server",
                "mojang-obf:1.9.1:dedicated-server"),
            "1.9.3", "target reports 1.9.1", "neighboring requested version");
        rejects(cache, target("1.8.1", "dedicated-server", "forge-srg:1.8.1"),
            null, "expected runtime namespace", "wrong runtime namespace");
        rejects(cache, target("1.8.8", "dedicated-server",
                "mojang-obf:1.8.8:dedicated-server"),
            null, "no exact profile", "unsupported Feather version");
        System.out.println("Vanilla Feather exact profiles passed: " + count);
    }

    private static void verifyArtifactIdentity(ArtifactCache cache) throws Exception {
        MojangProvider.Distribution distribution = MojangProvider.resolveDistribution(
            "1.9.1", "dedicated-server", cache, true, false);
        Map<String, Object> info = target(
            null, "dedicated-server", null);
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) info.get("target");
        target.put("minecraftVersionConfidence", "unknown");
        List<Map<String, Object>> artifacts = new ArrayList<Map<String, Object>>();
        Map<String, Object> artifact = new LinkedHashMap<String, Object>();
        artifact.put("path", distribution.distribution.file.getCanonicalPath());
        artifacts.add(artifact);
        target.put("gameArtifacts", artifacts);
        MappedSourceProvider.Resolution resolution = MappedSourceProvider.resolve(
            info, "feather", "1.9.1", cache, true, false, false);
        check("target-artifact-sha256".equals(resolution.report.get("identityProof")),
            "artifact-bound explicit identity");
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
                target, "feather", requestedVersion, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(message);
        }
        check(rejected, label);
    }

    private static Map<String, Object> target(
        String version,
        String side,
        String runtimeNamespace) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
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
