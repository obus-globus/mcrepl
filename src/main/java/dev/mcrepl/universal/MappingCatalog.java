package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** User-visible inventory of dynamic and pinned friendly-mapping providers. */
final class MappingCatalog {
    private MappingCatalog() {}

    static Map<String, Object> status(
        String minecraftVersion,
        String loader,
        File cacheRoot,
        boolean offline,
        boolean refresh) throws Exception {
        if (loader != null && !"vanilla".equals(loader) && !"fabric".equals(loader)
            && !"legacy-fabric".equals(loader) && !"forge".equals(loader)
            && !"neoforge".equals(loader)) {
            throw new IllegalArgumentException("unsupported loader filter: " + loader);
        }
        ArtifactCache cache = new ArtifactCache(
            cacheRoot == null ? ArtifactCache.defaultRoot() : cacheRoot);
        List<Map<String, Object>> profiles = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> dynamicProviders = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> crossLoaderRoutes = new ArrayList<Map<String, Object>>();

        if (loader == null || "vanilla".equals(loader)) {
            addMatching(profiles, VanillaMcpProvider.catalogProfiles(), minecraftVersion);
            addMatching(profiles, VanillaFeatherProvider.catalogProfiles(), minecraftVersion);
            if (minecraftVersion == null) {
                dynamicProviders.add(MojangProvider.catalogSummary());
            } else if (!VanillaMcpProvider.supportsVersion(minecraftVersion)
                && !VanillaFeatherProvider.supportsVersion(minecraftVersion)) {
                profiles.add(MojangProvider.inspectVersion(
                    minecraftVersion, cache, offline, refresh));
            }
        }
        if (loader == null || "fabric".equals(loader)) {
            addMatching(profiles, FabricProvider.catalogProfiles(), minecraftVersion);
        }
        if (loader == null || "legacy-fabric".equals(loader)) {
            addMatching(profiles, LegacyFabricProvider.catalogProfiles(), minecraftVersion);
        }
        if (loader == null || "forge".equals(loader)) {
            addMatching(profiles, ForgeProvider.catalogProfiles(), minecraftVersion);
        }
        if (loader == null || "neoforge".equals(loader)) {
            addMatching(profiles, NeoForgeProvider.catalogProfiles(), minecraftVersion);
            dynamicProviders.add(NeoForgeProvider.catalogSummary());
        }
        for (Map<String, Object> route : CrossLoaderProvider.catalogRoutes()) {
            if ((loader == null || loader.equals(route.get("loader")))
                && (minecraftVersion == null || minecraftVersion.equals(route.get("minecraftVersion")))) {
                crossLoaderRoutes.add(route);
            }
        }

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("schema", Integer.valueOf(1));
        if (minecraftVersion != null) result.put("minecraftVersion", minecraftVersion);
        if (loader != null) result.put("loader", loader);
        result.put("profiles", profiles);
        result.put("dynamicProviders", dynamicProviders);
        result.put("crossLoaderRoutes", crossLoaderRoutes);
        result.put("matchCount", Integer.valueOf(profiles.size()));
        return result;
    }

    private static void addMatching(
        List<Map<String, Object>> destination,
        List<Map<String, Object>> candidates,
        String version) {
        for (Map<String, Object> candidate : candidates) {
            if (version == null || version.equals(candidate.get("minecraftVersion"))) {
                destination.add(candidate);
            }
        }
    }
}
