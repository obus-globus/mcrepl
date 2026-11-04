package fixture;

import java.lang.reflect.Method;
import java.util.Map;

/** Drives the owned test client through its ordinary create-world flow without loader APIs. */
public final class OpenIntegratedServerSnippet {
    private static final String OPENING = "dev.mcrepl.fixture.integrated.opening";
    private static final String CREATING = "dev.mcrepl.fixture.integrated.creating";

    private OpenIntegratedServerSnippet() {}

    public static Object run(Map<String, Object> context) throws Exception {
        Class<?> minecraft = Class.forName("net.minecraft.client.Minecraft");
        Object instance = minecraft.getMethod("getInstance").invoke(null);
        if (Boolean.TRUE.equals(minecraft.getMethod("hasSingleplayerServer").invoke(instance))) {
            return "integrated-server-started";
        }
        if (!Boolean.TRUE.equals(minecraft.getMethod("isGameLoadFinished").invoke(instance))) {
            return "integrated-server-waiting-for-client-load";
        }

        Object gui = minecraft.getField("gui").get(instance);
        Object screen = gui.getClass().getMethod("screen").invoke(gui);
        if (screen != null
            && "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen".equals(
                screen.getClass().getName())
            && System.getProperty(CREATING) == null) {
            Method create = screen.getClass().getDeclaredMethod("onCreate");
            create.setAccessible(true);
            System.setProperty(CREATING, "true");
            create.invoke(screen);
            return "integrated-server-creating";
        }

        if (System.getProperty(OPENING) == null) {
            Class<?> createWorld = Class.forName("net.minecraft.client.gui.screens.worldselection.CreateWorldScreen");
            Method openFresh = createWorld.getMethod("openFresh", minecraft, Runnable.class);
            System.setProperty(OPENING, "true");
            Runnable noOp = () -> {};
            openFresh.invoke(null, instance, noOp);
            return "integrated-server-opening";
        }
        return "integrated-server-waiting;screen=" + (screen == null ? "null" : screen.getClass().getName());
    }

}
