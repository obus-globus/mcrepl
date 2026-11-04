package fixture;

import java.util.Map;
import net.minecraft.SharedConstants;

/** Compiled against Mojmap and remapped by the CLI into the target server namespace. */
public final class MojmapServerSnippet {
    private MojmapServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (SharedConstants.getCurrentVersion() == null) {
            throw new IllegalStateException("Minecraft has no current WorldVersion");
        }
        return "mojmap=current-version-present"
            + ";mode=" + context.get("executionMode");
    }
}
