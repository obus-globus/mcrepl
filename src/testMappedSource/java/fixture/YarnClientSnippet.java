package fixture;

import java.util.Map;
import net.minecraft.client.MinecraftClient;

/** Compiled against pinned Yarn and dispatched through the Fabric client hook. */
public final class YarnClientSnippet {
    private YarnClientSnippet() {}

    public static Object run(Map<String, Object> context) {
        MinecraftClient client = MinecraftClient.getInstance();
        return "yarn-client;same=" + client.isOnThread()
            + ";mode=" + context.get("executionMode")
            + ";thread=" + Thread.currentThread().getName();
    }
}
