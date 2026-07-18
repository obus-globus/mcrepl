package dev.mcrepl.universal;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/** Offline validation proof for NeoForge identity and runtime-namespace boundaries. */
public final class NeoForgeProviderFixture {
    private NeoForgeProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));

        rejectsDirect(cache, target("forge", "1.21.4", "authoritative", "mojmap"),
            "requires a NeoForge target", "wrong loader");
        rejects(cache, target("neoforge", "1.21.4", "authoritative", "mojmap"),
            "yarn", null, "use --source-namespace=mojmap", "wrong namespace");
        rejects(cache, target("neoforge", "1.21.4", "hook-profile", "mojmap"),
            "mojmap", null, "authoritative target Minecraft version", "weak identity");
        rejects(cache, target("neoforge", "1.21.4", "authoritative", "forge-official-srg:1.21.4"),
            "mojmap", null, "requires a Mojmap runtime", "non-Mojmap runtime");
        rejects(cache, target("neoforge", "1.21.4", "authoritative", "mojmap"),
            "mojmap", "1.21.3", "target reports 1.21.4", "version mismatch");
        System.out.println("PASS: NeoForge provider validation boundaries");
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

    private static void rejectsDirect(
        ArtifactCache cache,
        Map<String, Object> info,
        String expectedMessage,
        String label) throws Exception {
        boolean rejected = false;
        try {
            NeoForgeProvider.resolve(info, "mojmap", null, cache, true, false, false);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(expectedMessage);
        }
        if (!rejected) throw new AssertionError("failed: " + label);
    }

    private static Map<String, Object> target(
        String loader,
        String version,
        String confidence,
        String namespace) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", confidence);
        target.put("loader", loader);
        target.put("loaderVersion", "test");
        target.put("runtimeNamespace", namespace);
        target.put("distributionSide", "dedicated-server");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }
}
