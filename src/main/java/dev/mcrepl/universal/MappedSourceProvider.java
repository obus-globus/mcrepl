package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Selects an exact mapping pipeline from the target's authenticated identity. */
final class MappedSourceProvider {
    private MappedSourceProvider() {}

    /**
     * Uses the loader's own provider for its native namespaces and the cross-loader mapping graph
     * for every other namespace. When the graph has no route, the native provider still runs so
     * that the user receives its actionable namespace diagnostic.
     */
    static Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String loader = string(object(targetInfo.get("target"), "target identity").get("loader"));
        if (!"vanilla".equals(loader) && !"fabric".equals(loader) && !"legacy-fabric".equals(loader)
            && !"forge".equals(loader) && !"neoforge".equals(loader)) {
            throw new IllegalArgumentException(
                "mapped source is not implemented for loader=" + loader
                    + "; supported loaders: vanilla, fabric, legacy-fabric, forge, neoforge");
        }
        if (!nativeNamespace(loader, sourceNamespace)) {
            Resolution graph = CrossLoaderProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
            if (graph != null) return graph;
        }
        if ("vanilla".equals(loader)) {
            if ("feather".equals(sourceNamespace)) {
                return VanillaFeatherProvider.resolve(
                    targetInfo, requestedVersion, cache, offline, refresh, verbose);
            }
            if ("mcp".equals(sourceNamespace)) {
                return VanillaMcpProvider.resolve(
                    targetInfo, requestedVersion, cache, offline, refresh, verbose);
            }
            if ("mojmap".equals(sourceNamespace)) {
                return fromMojang(MojangProvider.resolve(
                    targetInfo, requestedVersion, cache, offline, refresh, verbose));
            }
            throw new IllegalArgumentException(
                "Vanilla has no " + sourceNamespace + " mapping route for this target; use"
                    + " --source-namespace=feather, mcp, or mojmap where the version is profiled");
        }
        if ("fabric".equals(loader)) {
            return FabricProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        }
        if ("legacy-fabric".equals(loader)) {
            return LegacyFabricProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        }
        if ("forge".equals(loader)) {
            return ForgeProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        }
        return NeoForgeProvider.resolve(
            targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
    }

    private static boolean nativeNamespace(String loader, String sourceNamespace) {
        if ("vanilla".equals(loader)) {
            return "feather".equals(sourceNamespace) || "mcp".equals(sourceNamespace)
                || "mojmap".equals(sourceNamespace);
        }
        if ("fabric".equals(loader)) {
            return "mojmap".equals(sourceNamespace) || "yarn".equals(sourceNamespace);
        }
        if ("legacy-fabric".equals(loader)) return "yarn".equals(sourceNamespace);
        if ("forge".equals(loader)) {
            return "mcp".equals(sourceNamespace) || "mojmap".equals(sourceNamespace);
        }
        return "mojmap".equals(sourceNamespace);
    }

    static Resolution fromMojang(MojangProvider.Resolution mojang) {
        List<Stage> stages = new ArrayList<Stage>();
        // Named releases need no submission remap; an identity stage would only re-read the game JAR.
        if (!mojang.mappings.isIdentity()) {
            stages.add(new Stage("mojmap-to-runtime", mojang.namedGameJar, mojang.mappings));
        }
        return new Resolution(mojang.compileClasspath, stages, mojang.report);
    }

    /**
     * Validates the identity fields shared by every provider.
     *
     * @param loader the required loader, or null when the caller validates it separately
     * @param reportedVersionRequired whether only a loader-reported Minecraft version is acceptable;
     *     providers that can prove an explicit {@code --minecraft} against official artifacts pass
     *     false
     */
    static ProviderTarget providerTarget(
        Map<String, Object> targetInfo,
        String loader,
        String provider,
        String requestedVersion,
        boolean reportedVersionRequired) {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (loader != null && !loader.equals(string(target.get("loader")))) {
            throw new IllegalArgumentException(
                "the " + provider + " provider requires a " + loaderLabel(loader)
                    + " target; detected loader=" + target.get("loader"));
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the " + provider + " provider requires a client or dedicated-server distribution;"
                    + " detected side=" + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        if (requestedVersion != null && detectedVersion != null
            && !detectedVersion.equals(requestedVersion)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + requestedVersion + " but target reports " + detectedVersion);
        }
        boolean authoritative = detectedVersion != null
            && "authoritative".equals(string(target.get("minecraftVersionConfidence")));
        if (reportedVersionRequired && !authoritative) {
            throw new IllegalArgumentException(
                provider + " mapped source requires an authoritative target Minecraft version"
                    + " reported by the loader; --minecraft can confirm it but cannot replace it");
        }
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        return new ProviderTarget(target, side, version, authoritative);
    }

    private static String loaderLabel(String loader) {
        if ("legacy-fabric".equals(loader)) return "Legacy Fabric";
        if ("neoforge".equals(loader)) return "NeoForge";
        return Character.toUpperCase(loader.charAt(0)) + loader.substring(1);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static final class ProviderTarget {
        final Map<String, Object> target;
        final String side;
        final String version;
        final boolean authoritativeVersion;
        final String loaderVersion;
        final String runtimeNamespace;
        /** Raw loader-reported namespace; Fabric reports {@code official} for named releases. */
        final String runtimeNamespaceRaw;

        ProviderTarget(
            Map<String, Object> target,
            String side,
            String version,
            boolean authoritativeVersion) {
            this.target = target;
            this.side = side;
            this.version = version;
            this.authoritativeVersion = authoritativeVersion;
            this.loaderVersion = string(target.get("loaderVersion"));
            this.runtimeNamespace = string(target.get("runtimeNamespace"));
            String raw = string(target.get("runtimeNamespaceRaw"));
            this.runtimeNamespaceRaw = raw == null ? runtimeNamespace : raw;
        }

        String requireLoaderVersion(String label) {
            if (loaderVersion == null || loaderVersion.isEmpty()) {
                throw new IllegalArgumentException(label + " Loader version evidence is absent");
            }
            return loaderVersion;
        }
    }

    static final class Resolution {
        final List<File> compileClasspath;
        final List<Stage> stages;
        final Map<String, Object> report;

        Resolution(List<File> compileClasspath, List<Stage> stages, Map<String, Object> report) {
            this.compileClasspath = Collections.unmodifiableList(new ArrayList<File>(compileClasspath));
            this.stages = Collections.unmodifiableList(new ArrayList<Stage>(stages));
            this.report = report;
        }
    }

    static final class Stage {
        final String name;
        final File sourceHierarchyJar;
        final NameMappings mappings;

        Stage(String name, File sourceHierarchyJar, NameMappings mappings) {
            this.name = name;
            this.sourceHierarchyJar = sourceHierarchyJar;
            this.mappings = mappings;
        }
    }

    static final class RuntimeBridge {
        final List<Stage> stages;
        final Map<String, Object> report;

        RuntimeBridge(List<Stage> stages, Map<String, Object> report) {
            this.stages = Collections.unmodifiableList(new ArrayList<Stage>(stages));
            this.report = report;
        }
    }
}
