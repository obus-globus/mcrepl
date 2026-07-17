package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/** Offline validation-boundary proof for the exact Legacy Fabric catalog. */
public final class LegacyFabricProviderFixture {
    private LegacyFabricProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));

        rejects(cache, target("1.7.10", "authoritative", "intermediary", "0.19.3"),
            "mojmap", null, "use --source-namespace=yarn", "non-Yarn namespace");
        rejects(cache, target("1.7.10", "authoritative", "intermediary", "0.19.3"),
            "yarn", "1.12.2", "target reports 1.7.10", "neighboring version");
        rejects(cache, target("1.7.10", "hook-profile", "intermediary", "0.19.3"),
            "yarn", null, "authoritative target Minecraft version", "weak identity");
        rejects(cache, target("1.7.10", "authoritative", "official", "0.19.3"),
            "yarn", null, "expected runtime namespace intermediary", "wrong runtime namespace");
        rejects(cache, target("1.7.10", "authoritative", "intermediary", null),
            "yarn", null, "Loader version evidence is absent", "missing loader version");
        rejects(cache, target("1.8.9", "authoritative", "intermediary", "0.19.3"),
            "yarn", null, "currently supports 1.7.10 and 1.12.2", "uncatalogued version");
        System.out.println("Legacy Fabric provider validation fixture passed");
    }

    private static void rejects(
        ArtifactCache cache,
        Map<String, Object> info,
        String namespace,
        String requestedVersion,
        String expectedMessage,
        String label) throws Exception {
        boolean rejected = false;
        try {
            MappedSourceProvider.resolve(
                info, namespace, requestedVersion, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(expectedMessage);
        }
        if (!rejected) throw new AssertionError("failed: " + label);
    }

    private static Map<String, Object> target(
        String version,
        String confidence,
        String namespace,
        String loaderVersion) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", confidence);
        target.put("loader", "legacy-fabric");
        target.put("loaderVersion", loaderVersion);
        target.put("runtimeNamespace", namespace);
        target.put("runtimeNamespaceRaw", namespace);
        target.put("distributionSide", "dedicated-server");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }
}
