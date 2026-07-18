package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dynamic Mojmap provider for NeoForge runtimes that retain official names. */
final class NeoForgeProvider {
    private NeoForgeProvider() {}

    static Map<String, Object> catalogSummary() {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "neoforge");
        row.put("provider", "neoforge-mojmap");
        row.put("versionPolicy", "exact authoritative target version");
        row.put("sourceNamespace", "mojmap");
        row.put("runtimeNamespace", "mojmap");
        row.put("availability", "runtime-conditioned");
        return row;
    }

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (!"neoforge".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the NeoForge provider requires a NeoForge target");
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the NeoForge provider requires a client or dedicated-server distribution; detected side="
                    + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        if (!"authoritative".equals(string(target.get("minecraftVersionConfidence")))) {
            throw new IllegalArgumentException(
                "NeoForge mapped source requires an authoritative target Minecraft version");
        }
        if (!"mojmap".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=mojmap");
        }
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (!"mojmap".equals(runtimeNamespace)) {
            throw new IllegalArgumentException(
                "NeoForge Mojmap source requires a Mojmap runtime; detected " + runtimeNamespace);
        }

        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "mojmap-identity", official.namedGameJar, NameMappings.identity()));
        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "neoforge");
        report.put("sourceNamespace", "mojmap");
        report.put("loaderVersion", string(target.get("loaderVersion")));
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("identityProof", "authoritative-neoforge-version-and-mojmap-runtime");
        report.put("mappingPipeline", "mojmap-identity");
        return new MappedSourceProvider.Resolution(
            new ArrayList<File>(official.compileClasspath), stages, report);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
