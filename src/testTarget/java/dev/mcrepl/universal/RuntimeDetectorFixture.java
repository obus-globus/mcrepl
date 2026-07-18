package dev.mcrepl.universal;

/** Regression for loader-class precedence in mixed compatibility runtimes. */
public final class RuntimeDetectorFixture {
    private RuntimeDetectorFixture() {}

    public static void main(String[] arguments) {
        String loader = RuntimeDetector.observeLoaderClass("none", "net.minecraftforge.fml.ModList");
        check("forge".equals(loader), "Forge detection");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.neoforged.fml.ModList");
        check("neoforge".equals(loader), "NeoForge overrides compatibility Forge classes");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.minecraftforge.fml.loading.FMLLoader");
        check("neoforge".equals(loader), "Forge compatibility class cannot override NeoForge");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.fabricmc.loader.api.FabricLoader");
        check("fabric".equals(loader), "Fabric precedence");
        loader = RuntimeDetector.observeLoaderResource("forge", "neoforged_logo.png");
        check("neoforge".equals(loader), "historical NeoForge compatibility resource");
        System.out.println("PASS: runtime loader detection precedence");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
