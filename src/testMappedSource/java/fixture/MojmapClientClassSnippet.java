package fixture;

import java.util.Map;
import net.minecraft.client.Minecraft;

/** Cross-release client-distribution smoke using the stable Mojmap client class name. */
public final class MojmapClientClassSnippet {
    private MojmapClientClassSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (Minecraft.class == null) throw new AssertionError("missing Minecraft client class");
        return "mojmap-client=class-present;mode=" + context.get("executionMode");
    }
}
