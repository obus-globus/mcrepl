package fixture;

import java.util.Map;
import net.minecraft.util.MathHelper;

/** Cross-release MCP class-name remap smoke for the pre-util.math package. */
public final class McpUtilServerSnippet {
    private McpUtilServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (MathHelper.class == null) throw new AssertionError("missing MathHelper");
        return "mcp=class-present;mode=" + context.get("executionMode");
    }
}
