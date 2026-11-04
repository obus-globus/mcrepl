package fixture;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Compiled against pinned Legacy Yarn and remapped into Legacy Fabric Intermediary. */
public final class LegacyYarnServerSnippet {
    private LegacyYarnServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = MathHelper.floor(3.75D);
        return "legacy-yarn;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
