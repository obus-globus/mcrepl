package dev.mcrepl.universal;

/** Focused non-GUI regression for JVM command classification. */
public final class InjectorUiDiscoveryFixture {
    private InjectorUiDiscoveryFixture() {}

    public static void main(String[] arguments) {
        expect(true, "net.minecraft.client.main.Main");
        expect(true, "net.fabricmc.loader.impl.launch.knot.KnotClient");
        expect(true, "org.prismlauncher.EntryPoint");
        expect(true, "org.multimc.EntryPoint");
        expect(true, "cpw.mods.bootstraplauncher.BootstrapLauncher");
        expect(true, "fabric-server-launch.jar nogui");
        expect(true, "-jar server.jar nogui");
        expect(false, "org.gradle.launcher.daemon.bootstrap.GradleDaemon 9.3.1");
        expect(false, "com.intellij.idea.Main");
        expect(false, null);
        System.out.println("PASS: injector UI JVM classification fixture");
    }

    private static void expect(boolean expected, String command) {
        boolean actual = InjectorUi.isLikelyMinecraftCommand(command);
        if (actual != expected) {
            throw new AssertionError("classification=" + actual + " expected=" + expected + " command=" + command);
        }
    }
}
