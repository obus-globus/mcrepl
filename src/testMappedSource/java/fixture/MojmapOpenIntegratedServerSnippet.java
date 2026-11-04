package fixture;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;

/** Drives the owned test client through its ordinary create-world UI using Mojmap symbols. */
public final class MojmapOpenIntegratedServerSnippet {
    private static final String OPENING = "dev.mcrepl.test.mojmap.integrated.opening";
    private static final String CREATING = "dev.mcrepl.test.mojmap.integrated.creating";

    private MojmapOpenIntegratedServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.hasSingleplayerServer()) return "integrated-server-started";

        Screen screen = minecraft.screen;
        if (screen instanceof CreateWorldScreen) {
            StringBuilder labels = new StringBuilder();
            for (GuiEventListener child : screen.children()) {
                if (!(child instanceof Button)) continue;
                Button button = (Button) child;
                String label = button.getMessage().getString();
                if (labels.length() > 0) labels.append('|');
                labels.append(label);
                if (button.active && "Create New World".equals(label)
                    && System.getProperty(CREATING) == null) {
                    System.setProperty(CREATING, "true");
                    Thread scheduler = new Thread(() -> minecraft.execute(button::onPress),
                        "mcrepl-test-create-world-scheduler");
                    scheduler.setDaemon(true);
                    scheduler.start();
                    return "integrated-server-creating-scheduled";
                }
            }
            return "integrated-server-waiting;screen=CreateWorldScreen;buttons=" + labels;
        }

        if (System.getProperty(OPENING) == null) {
            System.setProperty(OPENING, "true");
            Thread scheduler = new Thread(() -> minecraft.execute(() ->
                CreateWorldScreen.openFresh(minecraft, minecraft.screen)),
                "mcrepl-test-world-scheduler");
            scheduler.setDaemon(true);
            scheduler.start();
            return "integrated-server-opening-scheduled";
        }
        return "integrated-server-waiting;screen="
            + (screen == null ? "null" : screen.getClass().getName());
    }
}
