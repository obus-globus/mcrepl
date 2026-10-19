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
        if (NeoForgeProvider.catalogProfiles().size() != 23) {
            throw new AssertionError("failed: NeoForge release-list profile count");
        }
        if (!"1.20.2".equals(NeoForgeProvider.catalogSummary().get("stableReleaseFrom"))) {
            throw new AssertionError("failed: dynamic NeoForge Mojmap floor");
        }



        Map<String, Object> legacy = target(
            "neoforge", "1.20.1", "authoritative", "forge-official-srg:1.20.1");
        MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
            legacy, "mojmap", null, cache, false, false, false);
        if (online.stages.size() != 2
            || !"tsrg-v2-official".equals(online.report.get("mappingFormat"))
            || ((Number) online.report.get("srgMethods")).intValue() < 40_000) {
            throw new AssertionError("failed: NeoForge 1.20.1 TSRG2 profile");
        }
        MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
            legacy, "mojmap", null, cache, true, false, false);
        if (!online.report.get("mcpConfigSha256").equals(offline.report.get("mcpConfigSha256"))) {
            throw new AssertionError("failed: NeoForge 1.20.1 offline mapping profile");
        }
        // The Loader build is provenance only; any 1.20.1 build shares the same MCPConfig.
        Map<String, Object> otherBuild = target(
            "neoforge", "1.20.1", "authoritative", "forge-official-srg:1.20.1");
        object(otherBuild.get("target")).put("loaderVersion", "47.1.105");
        MappedSourceProvider.Resolution compatible = MappedSourceProvider.resolve(
            otherBuild, "mojmap", null, cache, true, false, false);
        if (compatible.stages.size() != 2
            || !"47.1.105".equals(compatible.report.get("loaderVersion"))
            || !"1.20.1-47.1.106".equals(compatible.report.get("mappingProfileLoaderVersion"))
            || !"mapping-provenance-only".equals(compatible.report.get("loaderVersionPolicy"))) {
            throw new AssertionError("failed: non-pinned NeoForge 1.20.1 build");
        }

        rejectsDirect(cache, target("forge", "1.21.4", "authoritative", "mojmap"),
            "requires a NeoForge target", "wrong loader");
        rejects(cache, target("neoforge", "1.21.4", "authoritative", "mojmap"),
            "mcp", null, "NeoForge source namespace is not implemented: mcp", "unrouted namespace");

        rejects(cache, target("neoforge", null, "unknown", "mojmap"),
            "mojmap", "1.21.4", "--minecraft can confirm it but cannot replace it",
            "unreported version override");
        rejects(cache, target("neoforge", "1.21.4", "hook-profile", "mojmap"),
            "mojmap", null, "authoritative target Minecraft version", "weak identity");
        rejects(cache, target("neoforge", "1.21.4", "authoritative", "forge-official-srg:1.21.4"),
            "mojmap", null, "requires runtime namespace mojmap", "non-Mojmap runtime");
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return (Map<String, Object>) value;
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
        String loaderVersion = "test";
        for (Map<String, Object> profile : NeoForgeProvider.catalogProfiles()) {
            if (profile.get("minecraftVersion").equals(version)) {
                loaderVersion = String.valueOf(profile.get("loaderVersion"));
                break;
            }
        }
        target.put("loaderVersion", loaderVersion);
        target.put("runtimeNamespace", namespace);
        target.put("distributionSide", "dedicated-server");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return info;
    }
}
