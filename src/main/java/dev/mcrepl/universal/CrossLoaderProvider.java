package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicit exact-version mapping-graph routes whose source names are independent of runtime loader. */
final class CrossLoaderProvider {
    private CrossLoaderProvider() {}

    static boolean supports(String loader, String sourceNamespace) {
        return ("fabric".equals(loader) || "legacy-fabric".equals(loader))
                && "mcp".equals(sourceNamespace)
            || ("vanilla".equals(loader) || "forge".equals(loader))
                && "yarn".equals(sourceNamespace)
            || ("fabric".equals(loader) || "legacy-fabric".equals(loader)
                || "forge".equals(loader)) && "feather".equals(sourceNamespace);
    }

    static List<Map<String, Object>> catalogRoutes() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        addMcpFabricRoutes(result, FabricProvider.catalogProfiles(), "fabric");
        addMcpFabricRoutes(result, LegacyFabricProvider.catalogProfiles(), "legacy-fabric");
        addFeatherRoutes(result, FabricProvider.catalogProfiles(), "fabric");
        addFeatherRoutes(result, LegacyFabricProvider.catalogProfiles(), "legacy-fabric");
        addFeatherRoutes(result, ForgeProvider.catalogProfiles(), "forge");
        Map<String, Map<String, Object>> fabric = byVersion(FabricProvider.catalogProfiles());
        for (Map<String, Object> profile : fabric.values()) {
            if (!hasPortableYarn(profile)) continue;
            String version = string(profile.get("minecraftVersion"));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("provider", "mapping-graph");
            row.put("minecraftVersion", version);
            row.put("loader", "vanilla");
            row.put("sourceNamespace", "yarn");
            row.put("runtimeNamespace", MojangProvider.runtimeNamespace(version, "<side>"));
            row.put("mappingPipeline", "yarn->intermediary->mojang-obf");
            result.add(row);
        }
        for (Map<String, Object> forge : ForgeProvider.catalogProfiles()) {
            String version = string(forge.get("minecraftVersion"));
            Map<String, Object> fabricProfile = fabric.get(version);
            if (fabricProfile == null || !"mojmap".equals(forge.get("sourceNamespace"))) continue;
            if (!hasPortableYarn(fabricProfile)) continue;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("provider", "mapping-graph");
            row.put("minecraftVersion", version);
            row.put("loader", "forge");
            row.put("sourceNamespace", "yarn");
            row.put("runtimeNamespace", forge.get("runtimeNamespace"));
            row.put("mappingPipeline", "yarn->intermediary->official->" + forge.get("runtimeNamespace"));
            result.add(row);
        }
        return result;
    }

    private static void addFeatherRoutes(
        List<Map<String, Object>> result,
        List<Map<String, Object>> runtimeProfiles,
        String loader) {
        for (Map<String, Object> runtime : runtimeProfiles) {
            String version = string(runtime.get("minecraftVersion"));
            if (!VanillaFeatherProvider.supportsVersion(version)) continue;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("provider", "mapping-graph");
            row.put("minecraftVersion", version);
            row.put("loader", loader);
            row.put("sourceNamespace", "feather");
            row.put("runtimeNamespace", runtime.get("runtimeNamespace"));
            row.put("mappingPipeline", "feather->calamus->official->" + runtime.get("runtimeNamespace"));
            result.add(row);
        }
    }

    private static void addMcpFabricRoutes(
        List<Map<String, Object>> result,
        List<Map<String, Object>> runtimeProfiles,
        String loader) {
        for (Map<String, Object> runtime : runtimeProfiles) {
            String version = string(runtime.get("minecraftVersion"));
            if (!VanillaMcpProvider.supportsVersion(version)) continue;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("provider", "mapping-graph");
            row.put("minecraftVersion", version);
            row.put("loader", loader);
            row.put("sourceNamespace", "mcp");
            row.put("runtimeNamespace", "intermediary");
            row.put("mappingPipeline", "mcp->srg->official->intermediary");
            result.add(row);
        }
    }

    private static Map<String, Map<String, Object>> byVersion(List<Map<String, Object>> profiles) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> profile : profiles) {
            result.put(string(profile.get("minecraftVersion")), profile);
        }
        return result;
    }

    private static boolean hasPortableYarn(Map<String, Object> fabricProfile) {
        Object rawNamespaces = fabricProfile.get("sourceNamespaces");
        return rawNamespaces instanceof List
            && ((List<?>) rawNamespaces).contains("yarn")
            && "intermediary".equals(fabricProfile.get("runtimeNamespace"));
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
        String loader = string(target.get("loader"));
        String side = string(target.get("distributionSide"));
        if (!"client".equals(side) && !"dedicated-server".equals(side)) {
            throw new IllegalArgumentException(
                "cross-loader mappings require a client or dedicated-server target; detected side=" + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "cross-loader mappings require an exact target version or --minecraft");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        if (("fabric".equals(loader) || "legacy-fabric".equals(loader))
            && "mcp".equals(sourceNamespace)) {
            return mcpToFabric(
                targetInfo, target, loader, version, side,
                cache, offline, refresh, verbose);
        }
        if (("fabric".equals(loader) || "legacy-fabric".equals(loader))
            && "feather".equals(sourceNamespace)) {
            return featherToIntermediary(
                target, loader, version, side,
                cache, offline, refresh, verbose);
        }
        if ("forge".equals(loader) && "feather".equals(sourceNamespace)) {
            return featherToForge(
                targetInfo, version, side, cache, offline, refresh, verbose);
        }
        if ("vanilla".equals(loader) && "yarn".equals(sourceNamespace)) {
            return yarnToVanilla(
                target, version, side,
                cache, offline, refresh, verbose);
        }
        if ("forge".equals(loader) && "yarn".equals(sourceNamespace)) {
            return yarnToForge(
                targetInfo, version, side, cache, offline, refresh, verbose);
        }
        throw new IllegalArgumentException(
            "no exact cross-loader mapping route from " + sourceNamespace + " to loader " + loader);
    }

    private static MappedSourceProvider.Resolution featherToIntermediary(
        Map<String, Object> target,
        String loader,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String loaderVersion = validateIntermediaryTarget(target, loader, "Feather");
        MappedSourceProvider.Resolution source = VanillaFeatherProvider.resolvePortable(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.IntermediaryBridge bridge = "legacy-fabric".equals(loader)
            ? LegacyFabricProvider.intermediaryBridge(
                version, side, cache, offline, refresh, verbose)
            : FabricProvider.intermediaryBridge(
                version, side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages =
            new ArrayList<MappedSourceProvider.Stage>(source.stages);
        stages.add(new MappedSourceProvider.Stage(
            "official-to-intermediary", bridge.officialJar, bridge.officialToIntermediary));
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", "feather");
        report.put("runtimeLoader", loader);
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", "intermediary");
        report.put("mappingPipeline", stageNames(stages));
        report.put("sourceProfile", source.report);
        report.put("runtimeBridge", bridge.report);
        return new MappedSourceProvider.Resolution(source.compileClasspath, stages, report);
    }

    private static MappedSourceProvider.Resolution featherToForge(
        Map<String, Object> targetInfo,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        MappedSourceProvider.Resolution source = VanillaFeatherProvider.resolvePortable(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.RuntimeBridge runtime = ForgeProvider.runtimeFromOfficial(
            targetInfo, version, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages =
            new ArrayList<MappedSourceProvider.Stage>(source.stages);
        stages.addAll(runtime.stages);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", "feather");
        report.put("runtimeLoader", "forge");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("mappingPipeline", stageNames(stages));
        report.put("sourceProfile", source.report);
        report.put("runtimeBridge", runtime.report);
        return new MappedSourceProvider.Resolution(source.compileClasspath, stages, report);
    }

    private static MappedSourceProvider.Resolution yarnToVanilla(
        Map<String, Object> target,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String expectedRuntime = MojangProvider.runtimeNamespace(version, side);
        String runtime = string(target.get("runtimeNamespace"));
        if (runtime != null && !expectedRuntime.equals(runtime)) {
            throw new IllegalArgumentException(
                "Yarn->Vanilla expected runtime namespace " + expectedRuntime
                    + "; detected " + runtime);
        }

        MappedSourceProvider.Resolution source = FabricProvider.resolvePortableYarn(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.IntermediaryBridge intermediary = FabricProvider.intermediaryBridge(
            version, side, cache, offline, refresh, verbose);
        String identityProof = MojangProvider.verifyTargetArtifact(
            target,
            version,
            side,
            string(source.report.get("distributionArtifactSha256")),
            string(source.report.get("gameJarSha256")));
        List<MappedSourceProvider.Stage> stages =
            new ArrayList<MappedSourceProvider.Stage>(source.stages);
        stages.add(new MappedSourceProvider.Stage(
            "intermediary-to-mojang-obfuscated",
            intermediary.intermediaryJar,
            intermediary.officialToIntermediary.inverted()));
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", "yarn");
        report.put("runtimeLoader", "vanilla");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("runtimeNamespace", expectedRuntime);
        report.put("identityProof", identityProof);
        report.put("mappingPipeline", stageNames(stages));
        report.put("sourceProfile", source.report);
        report.put("intermediaryBridge", intermediary.report);
        return new MappedSourceProvider.Resolution(source.compileClasspath, stages, report);
    }

    private static MappedSourceProvider.Resolution mcpToFabric(
        Map<String, Object> targetInfo,
        Map<String, Object> target,
        String loader,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String loaderVersion = validateIntermediaryTarget(target, loader, "MCP");
        String runtime = string(target.get("runtimeNamespace"));

        MappedSourceProvider.Resolution source = VanillaMcpProvider.resolvePortable(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.IntermediaryBridge bridge = "legacy-fabric".equals(loader)
            ? LegacyFabricProvider.intermediaryBridge(
                version, side, cache, offline, refresh, verbose)
            : FabricProvider.intermediaryBridge(
                version, side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages =
            new ArrayList<MappedSourceProvider.Stage>(source.stages);
        stages.add(new MappedSourceProvider.Stage(
            "official-to-intermediary",
            bridge.officialJar,
            bridge.officialToIntermediary));
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", "mcp");
        report.put("runtimeLoader", loader);
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtime);
        report.put("mappingPipeline", "mcp->srg->official->intermediary");
        report.put("sourceProfile", source.report);
        report.put("runtimeBridge", bridge.report);
        return new MappedSourceProvider.Resolution(source.compileClasspath, stages, report);
    }

    private static String validateIntermediaryTarget(
        Map<String, Object> target,
        String loader,
        String sourceNamespace) {
        String route = sourceNamespace + "->" + loader;
        if (!"authoritative".equals(string(target.get("minecraftVersionConfidence")))) {
            throw new IllegalArgumentException(
                route + " requires authoritative target Minecraft metadata");
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (loaderVersion == null || loaderVersion.isEmpty()) {
            throw new IllegalArgumentException(route + " requires loader version evidence");
        }
        String runtime = string(target.get("runtimeNamespace"));
        String rawRuntime = string(target.get("runtimeNamespaceRaw"));
        if (rawRuntime == null) rawRuntime = runtime;
        if (!"intermediary".equals(runtime) || !"intermediary".equals(rawRuntime)) {
            throw new IllegalArgumentException(
                route + " requires intermediary runtime; detected "
                    + runtime + " (raw=" + rawRuntime + ')');
        }
        return loaderVersion;
    }

    private static MappedSourceProvider.Resolution yarnToForge(
        Map<String, Object> targetInfo,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        MappedSourceProvider.Resolution source = FabricProvider.resolvePortableYarn(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.IntermediaryBridge intermediary = FabricProvider.intermediaryBridge(
            version, side, cache, offline, refresh, verbose);
        MappedSourceProvider.RuntimeBridge runtime = ForgeProvider.runtimeFromOfficial(
            targetInfo, version, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages =
            new ArrayList<MappedSourceProvider.Stage>(source.stages);
        stages.add(new MappedSourceProvider.Stage(
            "intermediary-to-official",
            intermediary.intermediaryJar,
            intermediary.officialToIntermediary.inverted()));
        stages.addAll(runtime.stages);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", "yarn");
        report.put("runtimeLoader", "forge");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("mappingPipeline", stageNames(stages));
        report.put("sourceProfile", source.report);
        report.put("intermediaryBridge", intermediary.report);
        report.put("runtimeBridge", runtime.report);
        return new MappedSourceProvider.Resolution(source.compileClasspath, stages, report);
    }

    private static List<String> stageNames(List<MappedSourceProvider.Stage> stages) {
        List<String> result = new ArrayList<String>();
        for (MappedSourceProvider.Stage stage : stages) result.add(stage.name);
        return result;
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
