package dev.mcrepl.universal;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Offline validation-boundary proof for the exact Legacy Fabric catalog. */
public final class LegacyFabricProviderFixture {
    private LegacyFabricProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));

        List<Map<String, Object>> profiles = LegacyFabricProvider.catalogProfiles();
        Set<String> versions = new HashSet<String>();
        for (Map<String, Object> profile : profiles) {
            versions.add(String.valueOf(profile.get("minecraftVersion")));
        }
        String[] expectedVersions = {
            "1.7.10", "1.8", "1.8.1", "1.8.2", "1.8.3", "1.8.4", "1.8.5",
            "1.8.6", "1.8.7", "1.8.8", "1.8.9", "1.9.4", "1.10.2", "1.11.2",
            "1.12.2", "1.13.2"
        };
        if (profiles.size() != expectedVersions.length) {
            throw new AssertionError("expected " + expectedVersions.length
                + " Legacy Fabric profiles, got " + profiles.size());
        }
        for (String version : expectedVersions) {
            if (!versions.contains(version)) {
                throw new AssertionError("missing Legacy Fabric profile " + version);
            }
        }

        rejects(cache, target("1.7.10", "authoritative", "intermediary", "0.19.3"),
            "mojmap", null, "no mapping graph route from mojmap", "non-Yarn namespace");
        rejects(cache, target("1.7.10", "authoritative", "intermediary", "0.19.3"),
            "yarn", "1.12.2", "target reports 1.7.10", "neighboring version");
        rejects(cache, target("1.7.10", "hook-profile", "intermediary", "0.19.3"),
            "yarn", null, "authoritative target Minecraft version", "weak identity");
        rejects(cache, target("1.7.10", "authoritative", "official", "0.19.3"),
            "yarn", null, "expected runtime namespace intermediary", "wrong runtime namespace");
        rejects(cache, target("1.7.10", "authoritative", "intermediary", null),
            "yarn", null, "Loader version evidence is absent", "missing loader version");
        rejects(cache, target("1.9.3", "authoritative", "intermediary", "0.19.3"),
            "yarn", null, "has no profile for 1.9.3", "uncatalogued version");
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
