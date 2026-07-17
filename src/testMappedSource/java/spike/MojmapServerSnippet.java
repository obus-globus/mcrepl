package spike;

import java.util.Map;
import net.minecraft.SharedConstants;

/** Compiled against Mojmap and remapped by the CLI into the target server namespace. */
public final class MojmapServerSnippet {
    private MojmapServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        return "mojmap=" + SharedConstants.getCurrentVersion().getName()
            + ";mode=" + context.get("executionMode");
    }
}
