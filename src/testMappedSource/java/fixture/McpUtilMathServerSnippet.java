package fixture;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Cross-release MCP class-name remap smoke for the util.math package. */
public final class McpUtilMathServerSnippet {
    private McpUtilMathServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (MathHelper.class == null) throw new AssertionError("missing MathHelper");
        return "mcp=class-present;mode=" + context.get("executionMode");
    }
}
