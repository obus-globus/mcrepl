package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Launchless proof that the built-in catalog covers every generated stable target. */
public final class ReleaseCatalogFixture {
    private ReleaseCatalogFixture() {}

    public static void main(String[] arguments) throws Exception {
        ReleaseCatalog catalog = ReleaseCatalog.load();
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (ReleaseCatalog.Target target : catalog.targets) {
            Integer previous = counts.get(target.loader);
            counts.put(target.loader, Integer.valueOf(previous == null ? 1 : previous.intValue() + 1));
        }
        check(catalog.targets.size() == 452, "226 combinations on two sides; actual="
            + catalog.targets.size() + " counts=" + counts);
        check(Integer.valueOf(156).equals(counts.get("vanilla")), "78 Vanilla releases");
        check(Integer.valueOf(100).equals(counts.get("fabric")), "50 Fabric releases");
        check(Integer.valueOf(32).equals(counts.get("legacy-fabric")), "16 Legacy Fabric releases");
        check(Integer.valueOf(114).equals(counts.get("forge")), "57 Forge releases");
        check(Integer.valueOf(50).equals(counts.get("neoforge")), "25 NeoForge releases");
        check(catalog.identity.startsWith("builtin-release-v1:")
            && catalog.identity.length() == "builtin-release-v1:".length() + 64,
            "content-addressed catalog identity");
        check(ReleaseCatalog.javaFeature("1.7.10") == 8, "Java 8 era");
        check(ReleaseCatalog.javaFeature("1.17.1") == 16, "Java 16 era");
        check(ReleaseCatalog.javaFeature("1.18") == 17, "Java 17 era");
        check(ReleaseCatalog.javaFeature("1.20.5") == 21, "Java 21 era");
        check(ReleaseCatalog.javaFeature("26.2") == 25, "Java 25 era");
        for (String version : new String[] {"26.3", "26.4", "26.4.1"}) {
            for (String loader : new String[] {"vanilla", "fabric", "forge", "neoforge"}) {
                for (String side : new String[] {"client", "server"}) {
                    ReleaseCatalog.Target target = find(catalog, version, loader, side);
                    check("mojmap".equals(target.runtimeNamespace), target.selector() + " is named");
                    check(target.javaFeature == 25, target.selector() + " requires Java 25");
                }
            }
        }

        UniversalSource source = UniversalSource.parse("One.java",
            "import dev.mcrepl.api.ReplTarget;\n"
                + "@ReplTarget(versions=\"1.7.10\", loaders=\"vanilla\", sides=\"server\", "
                + "defaultMapping=\"mcp\") public class One { public static void run() {} }\n");
        List<ReleaseCatalog.Target> selected = catalog.matching(source.descriptor());
        check(selected.size() == 1, "closed source selector yields one target");
        check("1.7.10/vanilla/server/mojang-obf:1.7.10:dedicated-server".equals(
            selected.get(0).selector()), "exact old Vanilla selector");

        ReleaseCatalog.Target namedFabric = find(catalog, "26.2", "fabric", "client");
        @SuppressWarnings("unchecked")
        Map<String, Object> identity = (Map<String, Object>) namedFabric.targetInfo().get("target");
        check("mojmap".equals(identity.get("runtimeNamespace")), "named Fabric normalized namespace");
        check("official".equals(identity.get("runtimeNamespaceRaw")), "named Fabric raw namespace");
        System.out.println("PASS: release catalog targets=" + catalog.targets.size()
            + " identity=" + catalog.identity);
    }

    private static ReleaseCatalog.Target find(
        ReleaseCatalog catalog,
        String version,
        String loader,
        String side) {
        for (ReleaseCatalog.Target target : catalog.targets) {
            if (version.equals(target.minecraftVersion)
                && loader.equals(target.loader)
                && side.equals(target.side)) return target;
        }
        throw new AssertionError("missing target " + version + '/' + loader + '/' + side);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
