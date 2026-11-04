package fixture;

import java.util.Map;
import net.minecraft.util.MathHelper;

/** Compiled against MCP stable-22 and remapped through SRG into the target runtime. */
public final class Mcp189ServerSnippet {
    private Mcp189ServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = MathHelper.floor_double(3.75D);
        return "mcp;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
