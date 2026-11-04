package fixture;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Compiled against MCP stable-39 and remapped through SRG into the target runtime. */
public final class Mcp1122ServerSnippet {
    private Mcp1122ServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = MathHelper.floor(3.75D);
        return "mcp;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
