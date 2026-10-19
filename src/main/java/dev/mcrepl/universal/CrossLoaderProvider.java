package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Version-scoped mapping graph assembled from independent source and runtime edges. */
final class CrossLoaderProvider {
    private static final String OFFICIAL = "official";
    private static final String RUNTIME = "runtime";
    private static final List<SourceEdges> SOURCES = Arrays.<SourceEdges>asList(
        new FeatherEdges(), new McpEdges(), new YarnEdges());
    private static final List<RuntimeEdges> RUNTIMES = Arrays.<RuntimeEdges>asList(
        new VanillaRuntimeEdges(),
        new IntermediaryRuntimeEdges("fabric"),
        new IntermediaryRuntimeEdges("legacy-fabric"),
        new ForgeRuntimeEdges(),
        new NeoForgeRuntimeEdges());

    private CrossLoaderProvider() {}

    static List<Map<String, Object>> catalogRoutes() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (CatalogTarget target : catalogTargets()) {
            Context context = Context.catalog(target.loader, target.version, target.runtimeNamespace);
            for (SourceEdges source : SOURCES) {
                if (target.nativeSources.contains(source.namespace())) continue;
                Route route = route(context, source.namespace());
                if (route == null) continue;
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("provider", "mapping-graph");
                row.put("minecraftVersion", target.version);
                row.put("loader", target.loader);
                row.put("sourceNamespace", source.namespace());
                row.put("runtimeNamespace", target.runtimeNamespace);
                row.put("mappingPipeline", route.displayPipeline());
                row.put("mappingEdges", route.edgeIds());
                result.add(row);
            }
        }
        return result;
    }

    /** Returns null when no registered edges connect the source namespace to the target runtime. */
    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Context context = Context.runtime(targetInfo, requestedVersion);
        Route route = route(context, sourceNamespace);
        if (route == null) return null;

        List<File> compileClasspath = null;
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        List<Map<String, Object>> edgeReports = new ArrayList<Map<String, Object>>();
        Map<String, Object> sourceProfile = null;
        Map<String, Object> runtimeBridge = null;
        for (MappingGraph.Edge<EdgePlan> edge : route.path.edges) {
            Segment segment = edge.value.materialize(
                context, cache, offline, refresh, verbose);
            if (!segment.compileClasspath.isEmpty()) {
                if (compileClasspath != null) {
                    throw new IllegalStateException(
                        "mapping graph selected more than one compile-classpath source");
                }
                compileClasspath = segment.compileClasspath;
            }
            stages.addAll(segment.stages);
            Map<String, Object> edgeReport = new LinkedHashMap<String, Object>();
            edgeReport.put("id", edge.id);
            edgeReport.put("from", edge.from);
            edgeReport.put("to", edge.to);
            edgeReport.put("provider", segment.report.get("provider"));
            edgeReports.add(edgeReport);
            if (segment.source && sourceProfile == null) sourceProfile = segment.report;
            if (segment.runtime) runtimeBridge = segment.report;
        }
        if (compileClasspath == null) {
            throw new IllegalStateException("mapping graph route supplied no compile classpath");
        }

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "mapping-graph");
        report.put("sourceNamespace", sourceNamespace);
        report.put("runtimeLoader", context.loader);
        report.put("minecraftVersion", context.version);
        report.put("side", context.side);
        String loaderVersion = string(context.target.get("loaderVersion"));
        if (loaderVersion != null) report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", context.runtimeNamespace);
        report.put("mappingPipeline", stageNames(stages));
        report.put("graphPath", route.displayHops());
        report.put("graphCost", Integer.valueOf(route.path.cost));
        report.put("mappingEdges", edgeReports);
        report.put("sourceProfile", sourceProfile);
        report.put("runtimeBridge", runtimeBridge);
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    private static Route route(Context context, String sourceNamespace) {
        MappingGraph<EdgePlan> graph = new MappingGraph<EdgePlan>();
        for (SourceEdges source : SOURCES) {
            if (source.supports(context.version)) source.register(graph);
        }
        for (RuntimeEdges runtime : RUNTIMES) {
            if (runtime.supports(context)) runtime.register(graph, context);
        }
        MappingGraph.Path<EdgePlan> path = graph.shortestPath(sourceNamespace, RUNTIME);
        return path == null ? null : new Route(path);
    }

    private static List<CatalogTarget> catalogTargets() {
        List<CatalogTarget> result = new ArrayList<CatalogTarget>();
        addCatalogTargets(result, FabricProvider.catalogProfiles());
        addCatalogTargets(result, LegacyFabricProvider.catalogProfiles());
        addCatalogTargets(result, ForgeProvider.catalogProfiles());
        addCatalogTargets(result, NeoForgeProvider.catalogProfiles());

        Set<String> versions = new LinkedHashSet<String>();
        for (SourceEdges source : SOURCES) versions.addAll(source.catalogVersions());
        for (String version : versions) {
            result.add(new CatalogTarget(
                "vanilla", version, MojangProvider.runtimeNamespace(version, "<side>"),
                Arrays.asList("feather", "mcp", "mojmap")));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void addCatalogTargets(
        List<CatalogTarget> result,
        List<Map<String, Object>> profiles) {
        for (Map<String, Object> profile : profiles) {
            List<String> nativeSources = new ArrayList<String>();
            Object many = profile.get("sourceNamespaces");
            if (many instanceof List) {
                for (Object source : (List<Object>) many) nativeSources.add(string(source));
            } else {
                String source = string(profile.get("sourceNamespace"));
                if (source != null) nativeSources.add(source);
            }
            result.add(new CatalogTarget(
                string(profile.get("loader")),
                string(profile.get("minecraftVersion")),
                string(profile.get("runtimeNamespace")),
                nativeSources));
        }
    }

    private static List<String> versions(List<Map<String, Object>> profiles) {
        List<String> result = new ArrayList<String>();
        for (Map<String, Object> profile : profiles) {
            result.add(string(profile.get("minecraftVersion")));
        }
        return result;
    }

    private static boolean hasProfile(List<Map<String, Object>> profiles, String version) {
        for (Map<String, Object> profile : profiles) {
            if (version.equals(profile.get("minecraftVersion"))) return true;
        }
        return false;
    }

    private static Segment sourceStage(
        MappedSourceProvider.Resolution resolution,
        int index,
        boolean compileClasspath) {
        if (resolution.stages.size() <= index) {
            throw new IllegalStateException(
                "portable source provider omitted mapping stage " + index);
        }
        return new Segment(
            compileClasspath ? resolution.compileClasspath : Collections.<File>emptyList(),
            Collections.singletonList(resolution.stages.get(index)),
            resolution.report, true, false);
    }

    private static List<String> stageNames(List<MappedSourceProvider.Stage> stages) {
        List<String> result = new ArrayList<String>();
        for (MappedSourceProvider.Stage stage : stages) result.add(stage.name);
        return result;
    }

    private interface SourceEdges {
        String namespace();
        boolean supports(String version);
        List<String> catalogVersions();
        void register(MappingGraph<EdgePlan> graph);
    }

    private interface RuntimeEdges {
        boolean supports(Context context);
        void register(MappingGraph<EdgePlan> graph, Context context);
    }

    private interface EdgePlan {
        List<String> displayHops();
        Segment materialize(
            Context context,
            ArtifactCache cache,
            boolean offline,
            boolean refresh,
            boolean verbose) throws Exception;
    }

    private static final class FeatherEdges implements SourceEdges {
        @Override public String namespace() { return "feather"; }
        @Override public boolean supports(String version) {
            return VanillaFeatherProvider.supportsVersion(version);
        }
        @Override public List<String> catalogVersions() {
            return versions(VanillaFeatherProvider.catalogProfiles());
        }
        @Override public void register(MappingGraph<EdgePlan> graph) {
            graph.add("feather-to-calamus", "feather", "calamus", 1,
                new SourceStagePlan("feather", "calamus", SourceKind.FEATHER, 0, true));
            graph.add("calamus-to-official", "calamus", OFFICIAL, 1,
                new SourceStagePlan("calamus", "official", SourceKind.FEATHER, 1, false));
        }
    }

    private static final class McpEdges implements SourceEdges {
        @Override public String namespace() { return "mcp"; }
        @Override public boolean supports(String version) {
            return VanillaMcpProvider.supportsVersion(version);
        }
        @Override public List<String> catalogVersions() {
            return versions(VanillaMcpProvider.catalogProfiles());
        }
        @Override public void register(MappingGraph<EdgePlan> graph) {
            graph.add("mcp-to-srg", "mcp", "srg", 1,
                new SourceStagePlan("mcp", "srg", SourceKind.MCP, 0, true));
            graph.add("srg-to-official", "srg", OFFICIAL, 1,
                new SourceStagePlan("srg", "official", SourceKind.MCP, 1, false));
        }
    }

    private static final class YarnEdges implements SourceEdges {
        @Override public String namespace() { return "yarn"; }
        @Override public boolean supports(String version) {
            return FabricProvider.supportsPortableYarn(version);
        }
        @Override public List<String> catalogVersions() {
            List<String> result = new ArrayList<String>();
            for (Map<String, Object> profile : FabricProvider.catalogProfiles()) {
                String version = string(profile.get("minecraftVersion"));
                if (supports(version)) result.add(version);
            }
            return result;
        }
        @Override public void register(MappingGraph<EdgePlan> graph) {
            graph.add("yarn-to-intermediary", "yarn", "intermediary", 1,
                new YarnStagePlan(true));
            graph.add("intermediary-to-official", "intermediary", OFFICIAL, 1,
                new YarnStagePlan(false));
        }
    }

    private enum SourceKind { FEATHER, MCP }

    private static final class SourceStagePlan implements EdgePlan {
        private final List<String> hops;
        private final SourceKind kind;
        private final int stage;
        private final boolean compileClasspath;

        SourceStagePlan(
            String from,
            String to,
            SourceKind kind,
            int stage,
            boolean compileClasspath) {
            this.hops = Arrays.asList(from, to);
            this.kind = kind;
            this.stage = stage;
            this.compileClasspath = compileClasspath;
        }

        @Override public List<String> displayHops() { return hops; }

        @Override
        public Segment materialize(
            Context context,
            ArtifactCache cache,
            boolean offline,
            boolean refresh,
            boolean verbose) throws Exception {
            MappedSourceProvider.Resolution resolution = kind == SourceKind.FEATHER
                ? context.feather(cache, offline, refresh, verbose)
                : context.mcp(cache, offline, refresh, verbose);
            return sourceStage(resolution, stage, compileClasspath);
        }
    }

    private static final class YarnStagePlan implements EdgePlan {
        private final boolean source;

        YarnStagePlan(boolean source) { this.source = source; }

        @Override public List<String> displayHops() {
            return source
                ? Arrays.asList("yarn", "intermediary")
                : Arrays.asList("intermediary", "official");
        }

        @Override
        public Segment materialize(
            Context context,
            ArtifactCache cache,
            boolean offline,
            boolean refresh,
            boolean verbose) throws Exception {
            if (source) {
                return sourceStage(context.yarn(cache, offline, refresh, verbose), 0, true);
            }
            FabricProvider.IntermediaryBridge bridge =
                context.yarnBridge(cache, offline, refresh, verbose);
            MappedSourceProvider.Stage stage = new MappedSourceProvider.Stage(
                "intermediary-to-official",
                bridge.intermediaryJar(),
                bridge.officialToIntermediary.inverted());
            return new Segment(
                Collections.<File>emptyList(), Collections.singletonList(stage),
                bridge.report, true, false);
        }
    }

    private static final class VanillaRuntimeEdges implements RuntimeEdges {
        @Override public boolean supports(Context context) {
            return "vanilla".equals(context.loader);
        }

        @Override public void register(MappingGraph<EdgePlan> graph, Context context) {
            graph.add("official-to-vanilla-runtime", OFFICIAL, RUNTIME, 1,
                new EdgePlan() {
                    @Override public List<String> displayHops() {
                        return Arrays.asList("official", "mojang-obf");
                    }

                    @Override
                    public Segment materialize(
                        Context context,
                        ArtifactCache cache,
                        boolean offline,
                        boolean refresh,
                        boolean verbose) throws Exception {
                        String expected = MojangProvider.runtimeNamespace(
                            context.version, context.side);
                        if (!expected.equals(context.runtimeNamespace)) {
                            throw new IllegalArgumentException(
                                "Vanilla mapping graph expected runtime namespace " + expected
                                    + "; detected " + context.runtimeNamespace);
                        }
                        MojangProvider.Distribution distribution =
                            MojangProvider.resolveDistribution(
                                context.version, context.side, cache, offline, refresh);
                        String gameSha = ArtifactCache.sha256(distribution.gameJar);
                        String proof = MojangProvider.verifyTargetArtifact(
                            context.target, context.version, context.side,
                            distribution.distribution.sha256, gameSha);
                        Map<String, Object> report = new LinkedHashMap<String, Object>();
                        report.put("provider", "vanilla");
                        report.put("edge", "official->" + expected);
                        report.put("identityProof", proof);
                        report.put("gameJarSha256", gameSha);
                        return new Segment(
                            Collections.<File>emptyList(),
                            Collections.<MappedSourceProvider.Stage>emptyList(),
                            report, false, true);
                    }
                });
        }
    }

    private static final class IntermediaryRuntimeEdges implements RuntimeEdges {
        private final String loader;

        IntermediaryRuntimeEdges(String loader) { this.loader = loader; }

        @Override public boolean supports(Context context) {
            if (!loader.equals(context.loader)) return false;
            List<Map<String, Object>> profiles = "legacy-fabric".equals(loader)
                ? LegacyFabricProvider.catalogProfiles() : FabricProvider.catalogProfiles();
            return hasProfile(profiles, context.version);
        }

        @Override public void register(MappingGraph<EdgePlan> graph, Context context) {
            graph.add("official-to-" + loader + "-runtime", OFFICIAL, RUNTIME, 1,
                new IntermediaryRuntimePlan(loader));
        }
    }

    private static final class IntermediaryRuntimePlan implements EdgePlan {
        private final String loader;

        IntermediaryRuntimePlan(String loader) { this.loader = loader; }

        @Override public List<String> displayHops() {
            return Arrays.asList("official", "intermediary");
        }

        @Override
        public Segment materialize(
            Context context,
            ArtifactCache cache,
            boolean offline,
            boolean refresh,
            boolean verbose) throws Exception {
            validateIntermediaryTarget(context.target, loader);
            FabricProvider.IntermediaryBridge bridge = "legacy-fabric".equals(loader)
                ? LegacyFabricProvider.intermediaryBridge(
                    context.version, context.side, cache, offline, refresh, verbose)
                : FabricProvider.intermediaryBridge(
                    context.version, context.side, cache, offline, refresh, verbose);
            MappedSourceProvider.Stage stage = new MappedSourceProvider.Stage(
                "official-to-intermediary", bridge.officialJar, bridge.officialToIntermediary);
            return new Segment(
                Collections.<File>emptyList(), Collections.singletonList(stage),
                bridge.report, false, true);
        }
    }

    private static final class ForgeRuntimeEdges implements RuntimeEdges {
        @Override public boolean supports(Context context) {
            return "forge".equals(context.loader)
                && hasProfile(ForgeProvider.catalogProfiles(), context.version);
        }

        @Override public void register(MappingGraph<EdgePlan> graph, final Context context) {
            final String displayRuntime = catalogRuntimeName(context.runtimeNamespace);
            graph.add("official-to-forge-runtime", OFFICIAL, RUNTIME, 1,
                new EdgePlan() {
                    @Override public List<String> displayHops() {
                        return Arrays.asList("official", displayRuntime);
                    }

                    @Override
                    public Segment materialize(
                        Context context,
                        ArtifactCache cache,
                        boolean offline,
                        boolean refresh,
                        boolean verbose) throws Exception {
                        MappedSourceProvider.RuntimeBridge bridge =
                            ForgeProvider.runtimeFromOfficial(
                                context.targetInfo, context.version,
                                cache, offline, refresh, verbose);
                        return new Segment(
                            Collections.<File>emptyList(), bridge.stages,
                            bridge.report, false, true);
                    }
                });
        }
    }

    private static final class NeoForgeRuntimeEdges implements RuntimeEdges {
        @Override public boolean supports(Context context) {
            return "neoforge".equals(context.loader);
        }

        @Override public void register(MappingGraph<EdgePlan> graph, final Context context) {
            final String displayRuntime = catalogRuntimeName(context.runtimeNamespace);
            graph.add("official-to-neoforge-runtime", OFFICIAL, RUNTIME, 1,
                new EdgePlan() {
                    @Override public List<String> displayHops() {
                        return Arrays.asList("official", displayRuntime);
                    }

                    @Override
                    public Segment materialize(
                        Context context,
                        ArtifactCache cache,
                        boolean offline,
                        boolean refresh,
                        boolean verbose) throws Exception {
                        MappedSourceProvider.RuntimeBridge bridge =
                            NeoForgeProvider.runtimeFromOfficial(
                                context.targetInfo, context.version,
                                cache, offline, refresh, verbose);
                        return new Segment(
                            Collections.<File>emptyList(), bridge.stages,
                            bridge.report, false, true);
                    }
                });
        }
    }

    private static void validateIntermediaryTarget(Map<String, Object> target, String loader) {
        if (!"authoritative".equals(string(target.get("minecraftVersionConfidence")))) {
            throw new IllegalArgumentException(
                loader + " mapping graph requires authoritative target Minecraft metadata");
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (loaderVersion == null || loaderVersion.isEmpty()) {
            throw new IllegalArgumentException(
                loader + " mapping graph requires loader version evidence");
        }
        String runtime = string(target.get("runtimeNamespace"));
        String rawRuntime = string(target.get("runtimeNamespaceRaw"));
        if (rawRuntime == null) rawRuntime = runtime;
        if (!"intermediary".equals(runtime) || !"intermediary".equals(rawRuntime)) {
            throw new IllegalArgumentException(
                loader + " mapping graph requires intermediary runtime; detected "
                    + runtime + " (raw=" + rawRuntime + ')');
        }
    }

    private static String catalogRuntimeName(String runtimeNamespace) {
        if (runtimeNamespace == null) return "runtime";
        int separator = runtimeNamespace.indexOf(':');
        return separator < 0 ? runtimeNamespace : runtimeNamespace.substring(0, separator);
    }

    private static final class Segment {
        final List<File> compileClasspath;
        final List<MappedSourceProvider.Stage> stages;
        final Map<String, Object> report;
        final boolean source;
        final boolean runtime;

        Segment(
            List<File> compileClasspath,
            List<MappedSourceProvider.Stage> stages,
            Map<String, Object> report,
            boolean source,
            boolean runtime) {
            this.compileClasspath = compileClasspath;
            this.stages = stages;
            this.report = report;
            this.source = source;
            this.runtime = runtime;
        }
    }

    private static final class Route {
        final MappingGraph.Path<EdgePlan> path;

        Route(MappingGraph.Path<EdgePlan> path) { this.path = path; }

        List<String> displayHops() {
            List<String> result = new ArrayList<String>();
            for (MappingGraph.Edge<EdgePlan> edge : path.edges) {
                for (String hop : edge.value.displayHops()) {
                    if (result.isEmpty() || !result.get(result.size() - 1).equals(hop)) {
                        result.add(hop);
                    }
                }
            }
            return result;
        }

        String displayPipeline() {
            StringBuilder result = new StringBuilder();
            for (String hop : displayHops()) {
                if (result.length() != 0) result.append("->");
                result.append(hop);
            }
            return result.toString();
        }

        List<String> edgeIds() {
            List<String> result = new ArrayList<String>();
            for (MappingGraph.Edge<EdgePlan> edge : path.edges) result.add(edge.id);
            return result;
        }
    }

    private static final class CatalogTarget {
        final String loader;
        final String version;
        final String runtimeNamespace;
        final Set<String> nativeSources;

        CatalogTarget(
            String loader,
            String version,
            String runtimeNamespace,
            List<String> nativeSources) {
            this.loader = loader;
            this.version = version;
            this.runtimeNamespace = runtimeNamespace;
            this.nativeSources = new LinkedHashSet<String>(nativeSources);
        }
    }

    private static final class Context {
        final Map<String, Object> targetInfo;
        final Map<String, Object> target;
        final String loader;
        final String side;
        final String version;
        final String runtimeNamespace;
        private MappedSourceProvider.Resolution feather;
        private MappedSourceProvider.Resolution mcp;
        private MappedSourceProvider.Resolution yarn;
        private FabricProvider.IntermediaryBridge yarnBridge;

        Context(
            Map<String, Object> targetInfo,
            Map<String, Object> target,
            String loader,
            String side,
            String version,
            String runtimeNamespace) {
            this.targetInfo = targetInfo;
            this.target = target;
            this.loader = loader;
            this.side = side;
            this.version = version;
            this.runtimeNamespace = runtimeNamespace;
        }

        /** Runtime edges apply each loader's own identity proof when they materialize. */
        static Context runtime(Map<String, Object> targetInfo, String requestedVersion) {
            MappedSourceProvider.ProviderTarget selected = MappedSourceProvider.providerTarget(
                targetInfo, null, "mapping graph", requestedVersion, false);
            return new Context(
                targetInfo, selected.target, string(selected.target.get("loader")),
                selected.side, selected.version, selected.runtimeNamespace);
        }

        static Context catalog(String loader, String version, String runtimeNamespace) {
            Map<String, Object> target = new LinkedHashMap<String, Object>();
            target.put("loader", loader);
            target.put("minecraftVersion", version);
            target.put("distributionSide", "<side>");
            target.put("runtimeNamespace", runtimeNamespace);
            Map<String, Object> info = new LinkedHashMap<String, Object>();
            info.put("target", target);
            return new Context(info, target, loader, "<side>", version, runtimeNamespace);
        }

        MappedSourceProvider.Resolution feather(
            ArtifactCache cache, boolean offline, boolean refresh, boolean verbose) throws Exception {
            if (feather == null) {
                feather = VanillaFeatherProvider.resolvePortable(
                    version, side, cache, offline, refresh, verbose);
            }
            return feather;
        }

        MappedSourceProvider.Resolution mcp(
            ArtifactCache cache, boolean offline, boolean refresh, boolean verbose) throws Exception {
            if (mcp == null) {
                mcp = VanillaMcpProvider.resolvePortable(
                    version, side, cache, offline, refresh, verbose);
            }
            return mcp;
        }

        MappedSourceProvider.Resolution yarn(
            ArtifactCache cache, boolean offline, boolean refresh, boolean verbose) throws Exception {
            if (yarn == null) {
                yarn = FabricProvider.resolvePortableYarn(
                    version, side, cache, offline, refresh, verbose);
            }
            return yarn;
        }

        FabricProvider.IntermediaryBridge yarnBridge(
            ArtifactCache cache, boolean offline, boolean refresh, boolean verbose) throws Exception {
            if (yarnBridge == null) {
                yarnBridge = FabricProvider.intermediaryBridge(
                    version, side, cache, offline, refresh, verbose);
            }
            return yarnBridge;
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
