package fixture;

import java.util.Map;

/** Proves that a mod-only submission loader is parented to the transformed game loader. */
public final class GameVisibilitySnippet {
    private GameVisibilitySnippet() {}

    public static Object run(Map<String, Object> context) throws Exception {
        Class<?> minecraftServer = Class.forName("net.minecraft.server.MinecraftServer");
        ClassLoader loader = minecraftServer.getClassLoader();
        return minecraftServer.getName() + " via " + (loader == null ? "bootstrap" : loader.getClass().getName());
    }
}
