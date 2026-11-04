package fixture;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Cross-release Feather class-name remap smoke for old Vanilla releases. */
public final class FeatherMathServerSnippet {
    private FeatherMathServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        if (MathHelper.class == null) throw new AssertionError("missing MathHelper");
        return "feather=class-present;mode=" + context.get("executionMode");
    }
}
