package fixture;

import java.util.Map;
import net.minecraft.SharedConstants;

/** Compiled against pinned Yarn and remapped by the CLI into Intermediary. */
public final class YarnServerSnippet {
    private YarnServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (SharedConstants.getGameVersion() == null) {
            throw new IllegalStateException("Minecraft has no game version");
        }
        return "yarn=game-version-present"
            + ";mode=" + context.get("executionMode");
    }
}
