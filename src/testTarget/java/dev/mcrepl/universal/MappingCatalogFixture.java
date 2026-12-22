package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;

/** Plain-JVM regression for mapping catalog filtering and provider-owned defaults. */
public final class MappingCatalogFixture {
    private MappingCatalogFixture() {}

    @SuppressWarnings("unchecked")
    public static void main(String[] arguments) throws Exception {
        Path temporary = Files.createTempDirectory("mcrepl-catalog-fixture-");
        try {
            File cache = temporary.toFile();
            Map<String, Object> all = MappingCatalog.status(null, null, cache, true, false);
            List<Map<String, Object>> profiles = (List<Map<String, Object>>) all.get("profiles");
            List<Map<String, Object>> dynamic =
                (List<Map<String, Object>>) all.get("dynamicProviders");
            check(profiles.size() == 201, "static profile count");
            check(dynamic.size() == 2, "dynamic provider count");
            check("1.14.4".equals(dynamic.get(0).get("stableReleaseFrom")),
                "Vanilla Mojmap release floor");

            Map<String, Object> neoForge = MappingCatalog.status(
                null, "neoforge", cache, true, false);
            List<Map<String, Object>> neoForgeDynamic =
                (List<Map<String, Object>>) neoForge.get("dynamicProviders");
            List<Map<String, Object>> neoForgeProfiles =
                (List<Map<String, Object>>) neoForge.get("profiles");
            check(neoForgeProfiles.size() == 25, "NeoForge release-list profile count");
            check(neoForgeDynamic.size() == 1, "NeoForge dynamic provider filter");
            check("neoforge-mojmap".equals(neoForgeDynamic.get(0).get("provider")),
                "NeoForge provider");
            check("1.20.2".equals(neoForgeDynamic.get(0).get("stableReleaseFrom")),
                "NeoForge dynamic Mojmap floor");
            Map<String, Object> legacyNeoForge = MappingCatalog.status(
                "1.20.1", "neoforge", cache, true, false);
            List<Map<String, Object>> legacyNeoForgeProfiles =
                (List<Map<String, Object>>) legacyNeoForge.get("profiles");
            check(legacyNeoForgeProfiles.size() == 1, "NeoForge 1.20.1 exact filter");
            check("tsrg-v2-official".equals(
                legacyNeoForgeProfiles.get(0).get("mappingFormat")),
                "NeoForge 1.20.1 mapping format");

            Map<String, Object> yarnNeoForge = MappingCatalog.status(
                "1.21.4", "neoforge", cache, true, false);
            List<Map<String, Object>> yarnNeoForgeRoutes =
                (List<Map<String, Object>>) yarnNeoForge.get("crossLoaderRoutes");
            check(hasRoute(yarnNeoForgeRoutes, "yarn", "yarn->intermediary->official->mojmap")
                    && hasEdges(yarnNeoForgeRoutes, "yarn", "yarn-to-intermediary",
                        "intermediary-to-official", "official-to-neoforge-runtime"),
                "NeoForge exposes cross-loader Yarn");

            Map<String, Object> forge = MappingCatalog.status(
                "1.12.2", "forge", cache, true, false);
            List<Map<String, Object>> forgeProfiles =
                (List<Map<String, Object>>) forge.get("profiles");
            check(forgeProfiles.size() == 1, "Forge exact filter");
            check("stable-39".equals(forgeProfiles.get(0).get("mappingVersion")),
                "Forge mapping default");
            assertForgeFormat(cache, "1.20.4", "tsrg-v2-official", "forge-official-srg");
            assertForgeFormat(cache, "1.20.6", "identity", "mojmap");

            Map<String, Object> vanilla = MappingCatalog.status(
                "1.12.2", "vanilla", cache, true, false);
            List<Map<String, Object>> vanillaProfiles =
                (List<Map<String, Object>>) vanilla.get("profiles");
            check(vanillaProfiles.size() == 2, "old Vanilla exact mapping alternatives");
            check("vanilla-mcp".equals(vanillaProfiles.get(0).get("provider")),
                "old Vanilla provider");
            check("stable-39".equals(vanillaProfiles.get(0).get("mappingVersion")),
                "old Vanilla mapping default");

            Map<String, Object> featherVanilla = MappingCatalog.status(
                "1.10.1", "vanilla", cache, true, false);
            List<Map<String, Object>> featherProfiles =
                (List<Map<String, Object>>) featherVanilla.get("profiles");
            check(featherProfiles.size() == 1, "Vanilla Feather exact filter");
            check("vanilla-feather".equals(featherProfiles.get(0).get("provider")),
                "Vanilla Feather provider");
            check("1.10.1+build.1".equals(featherProfiles.get(0).get("mappingVersion")),
                "Vanilla Feather mapping version");

            Map<String, Object> legacyFabric = MappingCatalog.status(
                "1.10.2", "legacy-fabric", cache, true, false);
            List<Map<String, Object>> legacyFabricProfiles =
                (List<Map<String, Object>>) legacyFabric.get("profiles");
            check(legacyFabricProfiles.size() == 1, "Legacy Fabric exact filter");
            check("1.10.2+build.604".equals(legacyFabricProfiles.get(0).get("mappingVersion")),
                "Legacy Fabric mapping default");
            List<Map<String, Object>> legacyCross =
                (List<Map<String, Object>>) legacyFabric.get("crossLoaderRoutes");
            check(legacyCross.size() == 2
                    && hasRoute(legacyCross, "mcp", "mcp->srg->official->intermediary")
                    && hasRoute(legacyCross, "feather", "feather->calamus->official->intermediary"),
                "Legacy Fabric exposes cross-loader MCP and Feather");

            Map<String, Object> oldForge = MappingCatalog.status(
                "1.12.2", "forge", cache, true, false);
            List<Map<String, Object>> oldForgeRoutes =
                (List<Map<String, Object>>) oldForge.get("crossLoaderRoutes");
            check(hasRoute(oldForgeRoutes, "feather", "feather->calamus->official->forge-srg"),
                "old Forge exposes cross-loader Feather");
            check(hasEdges(oldForgeRoutes, "feather",
                    "feather-to-calamus", "calamus-to-official", "official-to-forge-runtime"),
                "old Forge route is graph-composed");

            Map<String, Object> yarnForge = MappingCatalog.status(
                "1.21.4", "forge", cache, true, false);
            List<Map<String, Object>> yarnForgeRoutes =
                (List<Map<String, Object>>) yarnForge.get("crossLoaderRoutes");
            check(yarnForgeRoutes.size() == 1
                    && "yarn".equals(yarnForgeRoutes.get(0).get("sourceNamespace")),
                "Forge exposes cross-loader Yarn");

            Map<String, Object> earlyFabric = MappingCatalog.status(
                "1.14", "fabric", cache, true, false);
            List<Map<String, Object>> earlyFabricProfiles =
                (List<Map<String, Object>>) earlyFabric.get("profiles");
            check(earlyFabricProfiles.size() == 1, "Fabric 1.14 exact filter");
            List<String> earlyNamespaces =
                (List<String>) earlyFabricProfiles.get(0).get("sourceNamespaces");
            check(earlyNamespaces.size() == 1 && earlyNamespaces.contains("yarn"),
                "Fabric 1.14 Yarn-only namespace");
            List<Map<String, Object>> earlyFabricRoutes =
                (List<Map<String, Object>>) earlyFabric.get("crossLoaderRoutes");
            check(hasRoute(earlyFabricRoutes, "feather", "feather->calamus->official->intermediary"),
                "Fabric 1.14 exposes cross-loader Feather");

            Map<String, Object> earlyVanilla = MappingCatalog.status(
                "1.14", "vanilla", cache, true, false);
            List<Map<String, Object>> earlyVanillaRoutes =
                (List<Map<String, Object>>) earlyVanilla.get("crossLoaderRoutes");
            check(earlyVanillaRoutes.size() == 1
                    && "yarn".equals(earlyVanillaRoutes.get(0).get("sourceNamespace"))
                    && "yarn->intermediary->official->mojang-obf".equals(
                        earlyVanillaRoutes.get(0).get("mappingPipeline")),
                "Vanilla 1.14 exposes cross-loader Yarn");

            Map<String, Object> absent = MappingCatalog.status(
                "1.20.1", "legacy-fabric", cache, true, false);
            check(((Number) absent.get("matchCount")).intValue() == 0, "empty exact filter");
            try {
                MappingCatalog.status(null, "quilt", cache, true, false);
                throw new AssertionError("unknown loader filter was accepted");
            } catch (IllegalArgumentException expected) {
                // Expected.
            }
            System.out.println("PASS: mapping catalog profiles=" + profiles.size()
                + " dynamic=" + dynamic.size());
        } finally {
            Files.walkFileTree(temporary, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                    throws IOException {
                    if (failure != null) throw failure;
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    private static boolean hasRoute(
        List<Map<String, Object>> routes,
        String sourceNamespace,
        String pipeline) {
        for (Map<String, Object> route : routes) {
            if (sourceNamespace.equals(route.get("sourceNamespace"))
                && pipeline.equals(route.get("mappingPipeline"))) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static boolean hasEdges(
        List<Map<String, Object>> routes,
        String sourceNamespace,
        String... expected) {
        for (Map<String, Object> route : routes) {
            if (!sourceNamespace.equals(route.get("sourceNamespace"))) continue;
            List<String> edges = (List<String>) route.get("mappingEdges");
            return java.util.Arrays.asList(expected).equals(edges);
        }
        return false;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }

    @SuppressWarnings("unchecked")
    private static void assertForgeFormat(
        File cache,
        String version,
        String mappingFormat,
        String runtimeNamespace) throws Exception {
        Map<String, Object> status = MappingCatalog.status(
            version, "forge", cache, true, false);
        List<Map<String, Object>> profiles =
            (List<Map<String, Object>>) status.get("profiles");
        check(profiles.size() == 1, "Forge " + version + " exact filter");
        check(mappingFormat.equals(profiles.get(0).get("mappingFormat")),
            "Forge " + version + " mapping format");
        check(runtimeNamespace.equals(profiles.get(0).get("runtimeNamespace")),
            "Forge " + version + " runtime namespace");
    }
}
