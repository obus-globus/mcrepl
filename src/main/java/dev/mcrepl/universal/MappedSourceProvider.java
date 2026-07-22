package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Selects an exact mapping pipeline from the target's authenticated identity. */
final class MappedSourceProvider {
    private MappedSourceProvider() {}

    @SuppressWarnings("unchecked")
    static Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Object rawTarget = targetInfo.get("target");
        if (!(rawTarget instanceof Map)) {
            throw new IllegalArgumentException("target identity is absent or invalid");
        }
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        String loader = string(target.get("loader"));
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
                MojangProvider.Resolution mojang = MojangProvider.resolve(
                    targetInfo, requestedVersion, cache, offline, refresh, verbose);
                return fromMojang(mojang);
            }
        } else if ("fabric".equals(loader)
            && ("mojmap".equals(sourceNamespace) || "yarn".equals(sourceNamespace))) {
            return FabricProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        } else if ("legacy-fabric".equals(loader) && "yarn".equals(sourceNamespace)) {
            return LegacyFabricProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        } else if ("forge".equals(loader)
            && ("mcp".equals(sourceNamespace) || "mojmap".equals(sourceNamespace))) {
            return ForgeProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        } else if ("neoforge".equals(loader) && "mojmap".equals(sourceNamespace)) {
            return NeoForgeProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion, cache, offline, refresh, verbose);
        }
        if ("vanilla".equals(loader) || "fabric".equals(loader)
            || "legacy-fabric".equals(loader) || "forge".equals(loader)
            || "neoforge".equals(loader)) {
            return CrossLoaderProvider.resolve(
                targetInfo, sourceNamespace, requestedVersion,
                cache, offline, refresh, verbose);
        }
        throw new IllegalArgumentException(
            "mapped source is not implemented for loader=" + loader
                + "; supported loaders: vanilla, fabric, legacy-fabric, forge, neoforge");
    }

    static Resolution fromMojang(MojangProvider.Resolution mojang) {
        List<Stage> stages = new ArrayList<Stage>();
        stages.add(new Stage("mojmap-to-runtime", mojang.namedGameJar, mojang.mappings));
        return new Resolution(mojang.compileClasspath, stages, mojang.report);
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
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

    static final class IntermediaryBridge {
        final File officialJar;
        final File intermediaryJar;
        final NameMappings officialToIntermediary;
        final Map<String, Object> report;

        IntermediaryBridge(
            File officialJar,
            File intermediaryJar,
            NameMappings officialToIntermediary,
            Map<String, Object> report) {
            this.officialJar = officialJar;
            this.intermediaryJar = intermediaryJar;
            this.officialToIntermediary = officialToIntermediary;
            this.report = report;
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
