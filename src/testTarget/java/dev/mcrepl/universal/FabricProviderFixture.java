package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/** Opt-in provider proof using the same verified cache and artifacts as the CLI. */
public final class FabricProviderFixture {
    private FabricProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));

        MappedSourceProvider.Resolution intermediary = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            null, cache, false, false, false);
        check(intermediary.stages.size() == 2, "1.21.4 mapping stage count");
        check("fabric".equals(intermediary.report.get("provider")), "1.21.4 provider");
        check("mojmap->official->intermediary".equals(
            intermediary.report.get("mappingPipeline")), "1.21.4 pipeline");
        check(((Number) intermediary.report.get("intermediaryClasses")).intValue() > 8_000,
            "1.21.4 Intermediary classes");
        MappedSourceProvider.Resolution intermediaryOffline = MappedSourceProvider.resolve(
            target("1.21.4", "0.17.2", "intermediary", "intermediary"),
            null, cache, true, false, false);
        check(intermediaryOffline.stages.size() == 2, "1.21.4 offline stage count");

        MappedSourceProvider.Resolution official = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "fabric-runtime:26.2:official", "official"),
            null, cache, false, false, false);
        check(official.stages.size() == 1, "26.2 identity stage count");
        check("mojmap->official(identity)".equals(
            official.report.get("mappingPipeline")), "26.2 pipeline");
        MappedSourceProvider.Resolution officialOffline = MappedSourceProvider.resolve(
            target("26.2", "0.19.3", "fabric-runtime:26.2:official", "official"),
            null, cache, true, false, false);
        check(officialOffline.stages.size() == 1, "26.2 offline stage count");

        boolean mismatchRejected = false;
        try {
            MappedSourceProvider.resolve(
                target("1.21.4", "0.17.2", "intermediary", "intermediary"),
                "1.20.1", cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            mismatchRejected = expected.getMessage().contains("target reports 1.21.4");
        }
        check(mismatchRejected, "neighboring version rejection");
        System.out.println("Fabric provider fixture passed: intermediary="
            + Json.encode(intermediary.report) + " official=" + Json.encode(official.report));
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
