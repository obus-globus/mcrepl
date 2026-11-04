package fixture;

import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/** Compiled against client Mojmap, remapped, and dispatched through the integrated-server hook. */
public final class MojmapIntegratedServerSnippet {
    private MojmapIntegratedServerSnippet() {}

    @SuppressWarnings("unchecked")
    public static Object run(Map<String, Object> context) {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (SharedConstants.getCurrentVersion() == null) {
            throw new IllegalStateException("Minecraft has no current WorldVersion");
        }
        Map<String, Object> runtime = (Map<String, Object>) context.get("runtime");
        Map<String, Object> target = (Map<String, Object>) runtime.get("target");
        return "mojmap-integrated;version=" + target.get("minecraftVersion")
            + ";same=" + (server != null && server.isSameThread())
            + ";mode=" + context.get("executionMode")
            + ";thread=" + Thread.currentThread().getName();
    }
}
