package spike;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Compiled against MCP snapshot 20210309 and remapped into the Forge 1.16.5 SRG runtime. */
public final class Mcp1165ServerSnippet {
    private Mcp1165ServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = MathHelper.floor(3.75D);
        return "mcp;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
