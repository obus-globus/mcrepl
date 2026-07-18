package dev.mcrepl.universal;

import java.io.File;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** Opt-in provider proof using the same verified cache and artifacts as the CLI. */
public final class FabricProviderFixture {
    private FabricProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));

        List<Map<String, Object>> profiles = FabricProvider.catalogProfiles();
        Set<String> versions = new HashSet<String>();
        for (Map<String, Object> profile : profiles) {
            versions.add(String.valueOf(profile.get("minecraftVersion")));
        }
        check(profiles.size() == 47, "generated Fabric profile count");
        check(versions.contains("1.14") && versions.contains("1.16.1")
            && versions.contains("1.21.11") && versions.contains("26.1")
            && versions.contains("26.2"), "Fabric release boundaries");
        verifyPreMojmapYarn(cache);

        MappedSourceProvider.Resolution intermediary = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            "mojmap", null, cache, false, false, false);
        check(intermediary.stages.size() == 2, "1.21.4 mapping stage count");
        check("fabric".equals(intermediary.report.get("provider")), "1.21.4 provider");
        check("mojmap->official->intermediary".equals(
            intermediary.report.get("mappingPipeline")), "1.21.4 pipeline");
        check(((Number) intermediary.report.get("intermediaryClasses")).intValue() > 8_000,
            "1.21.4 Intermediary classes");
        MappedSourceProvider.Resolution intermediaryOffline = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            "mojmap", null, cache, true, false, false);
        check(intermediaryOffline.stages.size() == 2, "1.21.4 offline stage count");

        MappedSourceProvider.Resolution yarn = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            "yarn", null, cache, false, false, false);
        check(yarn.stages.size() == 1, "1.21.4 Yarn submission stage count");
        check("1.21.4+build.8".equals(yarn.report.get("mappingVersion")), "Yarn mapping version");
        check("yarn->intermediary".equals(yarn.report.get("mappingPipeline")), "Yarn pipeline");
        check(((Number) yarn.report.get("yarnClasses")).intValue() > 8_000, "Yarn classes");
        check(new File(String.valueOf(yarn.report.get("compileJar"))).isFile(), "Yarn compile JAR");
        MappedSourceProvider.Resolution yarnOffline = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            "yarn", null, cache, true, false, false);
        check(yarnOffline.stages.size() == 1, "1.21.4 Yarn offline stage count");

        MappedSourceProvider.Resolution official = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "fabric-runtime:26.2:official", "official"),
            "mojmap", null, cache, false, false, false);
        check(official.stages.size() == 1, "26.2 identity stage count");
        check("mojmap->official(identity)".equals(
            official.report.get("mappingPipeline")), "26.2 pipeline");
        MappedSourceProvider.Resolution officialOffline = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "fabric-runtime:26.2:official", "official"),
            "mojmap", null, cache, true, false, false);
        check(officialOffline.stages.size() == 1, "26.2 offline stage count");

        boolean missingYarnRejected = false;
        try {
            MappedSourceProvider.resolve(
                target("26.2", "0.19.3", "fabric-runtime:26.2:official", "official"),
                "yarn", null, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            missingYarnRejected = expected.getMessage().contains("no pinned Yarn profile");
        }
        check(missingYarnRejected, "26.2 Yarn absence rejection");

        boolean mismatchRejected = false;
        try {
            MappedSourceProvider.resolve(
                target("1.21.4", "0.17.2", "intermediary", "intermediary"),
                "mojmap", "1.20.1", cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            mismatchRejected = expected.getMessage().contains("target reports 1.21.4");
        }
        check(mismatchRejected, "neighboring version rejection");
        System.out.println("Fabric provider fixture passed: intermediary="
            + Json.encode(intermediary.report) + " yarn=" + Json.encode(yarn.report)
            + " official=" + Json.encode(official.report));
    }

    private static void verifyPreMojmapYarn(ArtifactCache cache) throws Exception {
        String[][] profiles = {
            {"1.14", "1.14+build.21", "named-intermediary-normalized"},
            {"1.14.1", "1.14.1+build.10", "named-intermediary-normalized"},
            {"1.14.2", "1.14.2+build.7", "named-intermediary-normalized"},
            {"1.14.3", "1.14.3+build.13", "intermediary-named"}
        };
        for (String[] profile : profiles) {
            String version = profile[0];
            Map<String, Object> target = target(
                version, "0.19.3", "intermediary", "intermediary");
            MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
                target, "yarn", null, cache, false, false, false);
            check(online.stages.size() == 1, version + " Yarn stage count");
            check(profile[1].equals(online.report.get("mappingVersion")),
                version + " Yarn mapping version");
            check(profile[2].equals(online.report.get("yarnArtifactColumns")),
                version + " Yarn artifact orientation");
            check("yarn->intermediary".equals(online.report.get("mappingPipeline")),
                version + " Yarn pipeline");
            NameMappings.View submission = online.stages.get(0).mappings.namedToObfuscated(null);
            check("net/minecraft/class_3532".equals(
                submission.map("net/minecraft/util/math/MathHelper")),
                version + " Yarn class submission mapping");
            check("method_15357".equals(submission.mapMethodName(
                "net/minecraft/util/math/MathHelper", "floor", "(D)I")),
                version + " Yarn method submission mapping");
            ZipFile zip = new ZipFile(new File(String.valueOf(online.report.get("compileJar"))));
            try {
                check(zip.getEntry("net/minecraft/util/math/MathHelper.class") != null,
                    version + " Yarn MathHelper");
            } finally {
                zip.close();
            }
            MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
                target, "yarn", null, cache, true, false, false);
            check(online.report.get("compileJarSha256").equals(
                offline.report.get("compileJarSha256")), version + " Yarn offline compile JAR");
        }
        boolean mojmapRejected = false;
        try {
            MappedSourceProvider.resolve(
                target("1.14", "0.19.3", "intermediary", "intermediary"),
                "mojmap", null, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            mojmapRejected = expected.getMessage().contains("predates official Mojmap");
        }
        check(mojmapRejected, "pre-Mojmap Fabric namespace rejection");
    }

    private static Map<String, Object> target(
        String version,
        String loaderVersion,
        String runtimeNamespace,
        String rawNamespace) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("loader", "fabric");
        target.put("loaderVersion", loaderVersion);
        target.put("runtimeNamespace", runtimeNamespace);
        target.put("runtimeNamespaceRaw", rawNamespace);
        target.put("distributionSide", "dedicated-server");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
