package fixture;

import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.MinecraftClient;
import net.minecraft.server.integrated.IntegratedServer;

/** Compiled against client Yarn and dispatched through the Fabric integrated-server hook. */
public final class YarnIntegratedServerSnippet {
    private YarnIntegratedServerSnippet() {}

    @SuppressWarnings("unchecked")
    public static Object run(Map<String, Object> context) {
        IntegratedServer server = MinecraftClient.getInstance().getServer();
        if (SharedConstants.getGameVersion() == null) {
            throw new IllegalStateException("Minecraft has no game version");
        }
        Map<String, Object> runtime = (Map<String, Object>) context.get("runtime");
        Map<String, Object> target = (Map<String, Object>) runtime.get("target");
        return "yarn-integrated;version=" + target.get("minecraftVersion")
            + ";same=" + (server != null && server.isOnThread())
            + ";mode=" + context.get("executionMode")
            + ";thread=" + Thread.currentThread().getName();
    }
}
