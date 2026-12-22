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
        check(profiles.size() == 50, "generated Fabric profile count");
        check(versions.contains("1.14") && versions.contains("1.16.1")
            && versions.contains("1.21.11") && versions.contains("26.1")
            && versions.contains("26.2") && versions.contains("26.3")
            && versions.contains("26.4") && versions.contains("26.4.1"), "Fabric release boundaries");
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
        verifyCrossLoaderYarn(cache, "forge", "54.1.14", "official-to-forge-runtime");
        verifyCrossLoaderYarn(cache, "neoforge", "21.4.157", "official-to-neoforge-runtime");
        verifyLegacyTargetJarLibraries(cache);

        MappedSourceProvider.Resolution official = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "mojmap", "official"),
            "mojmap", null, cache, false, false, false);
        check(official.stages.isEmpty(), "26.2 identity needs no submission remap");
        check("mojmap->official(identity)".equals(
            official.report.get("mappingPipeline")), "26.2 pipeline");
        MappedSourceProvider.Resolution officialOffline = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "mojmap", "official"),
            "mojmap", null, cache, true, false, false);
        check(officialOffline.stages.isEmpty(), "26.2 offline stage count");

        boolean missingYarnRejected = false;
        try {
            MappedSourceProvider.resolve(
                target("26.2", "0.19.3", "mojmap", "official"),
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

    /** Yarn reaches named Forge/NeoForge 1.21.4 runtimes through Intermediary and official names. */
    @SuppressWarnings("unchecked")
    private static void verifyCrossLoaderYarn(
        ArtifactCache cache,
        String loader,
        String loaderVersion,
        String runtimeEdge) throws Exception {
        Map<String, Object> info = target("1.21.4", loaderVersion, "mojmap", "mojmap");
        ((Map<String, Object>) info.get("target")).put("loader", loader);
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            info, "yarn", null, cache, false, false, false);
        List<String> names = new java.util.ArrayList<String>();
        for (MappedSourceProvider.Stage stage : online.stages) names.add(stage.name);
        check(java.util.Arrays.asList(
                "yarn-to-intermediary", "intermediary-to-official", "official-to-mojmap").equals(names),
            loader + " Yarn graph stages " + names);
        check(String.valueOf(online.report.get("mappingEdges")).contains(runtimeEdge),
            loader + " Yarn runtime edge");
        NameMappings.View yarnToIntermediary = online.stages.get(0).mappings.namedToObfuscated(null);
        String intermediary = yarnToIntermediary.map("net/minecraft/util/math/MathHelper");
        NameMappings.View intermediaryToOfficial = online.stages.get(1).mappings.namedToObfuscated(null);
        NameMappings.View officialToMojmap = online.stages.get(2).mappings.namedToObfuscated(null);
        check("net/minecraft/util/Mth".equals(
                officialToMojmap.map(intermediaryToOfficial.map(intermediary))),
            loader + " Yarn class reaches Mojmap");
        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            info, "yarn", null, cache, true, false, false);
        check(offline.stages.size() == 3, loader + " Yarn graph offline");
    }

    /**
     * A live Legacy Fabric target exposes its own Intermediary game JAR; the client compile
     * classpath must still carry the official libraries that the client JAR does not shade.
     */
    private static void verifyLegacyTargetJarLibraries(ArtifactCache cache) throws Exception {
        File targetJar = LegacyFabricProvider.intermediaryBridge(
            "1.8.9", "client", cache, false, false, false).intermediaryJar();
        Map<String, Object> artifact = new LinkedHashMap<String, Object>();
        artifact.put("kind", "file");
        artifact.put("path", targetJar.getPath());
        artifact.put("materialized", Boolean.TRUE);
        Map<String, Object> info = target("1.8.9", "0.19.3", "intermediary", "intermediary");
        @SuppressWarnings("unchecked")
        Map<String, Object> identity = (Map<String, Object>) info.get("target");
        identity.put("loader", "legacy-fabric");
        identity.put("distributionSide", "client");
        identity.put("gameArtifacts", java.util.Collections.singletonList(artifact));
        MappedSourceProvider.Resolution resolved = MappedSourceProvider.resolve(
            info, "yarn", null, cache, false, false, false);
        check("authenticated-target-intermediary".equals(resolved.report.get("yarnCompileInput")),
            "Legacy Fabric target JAR compile input");
        boolean lwjgl = false;
        for (File entry : resolved.compileClasspath) {
            lwjgl |= containsEntry(entry, "org/lwjgl/opengl/GL11.class");
        }
        check(lwjgl, "Legacy Fabric client libraries with a target JAR: " + resolved.compileClasspath);
    }

    private static boolean containsEntry(File jar, String entry) throws Exception {
        ZipFile zip = new ZipFile(jar);
        try {
            return zip.getEntry(entry) != null;
        } finally {
            zip.close();
        }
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
