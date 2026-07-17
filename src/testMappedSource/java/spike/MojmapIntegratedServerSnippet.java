package spike;

import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/** Compiled against client Mojmap, remapped, and dispatched through the integrated-server hook. */
public final class MojmapIntegratedServerSnippet {
    private MojmapIntegratedServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return "mojmap-integrated;version=" + SharedConstants.getCurrentVersion().getName()
            + ";same=" + (server != null && server.isSameThread())
            + ";mode=" + context.get("executionMode")
            + ";thread=" + Thread.currentThread().getName();
    }
}
