package fixture;

import java.util.Map;
import net.minecraft.client.Minecraft;

/** Compiled against client Mojmap and remapped into the exact obfuscated client namespace. */
public final class MojmapClientSnippet {
    private MojmapClientSnippet() {}

    public static Object run(Map<String, Object> context) {
        Minecraft minecraft = Minecraft.getInstance();
        return "mojmap-client;same=" + minecraft.isSameThread()
            + ";mode=" + context.get("executionMode")
            + ";thread=" + Thread.currentThread().getName();
    }
}
