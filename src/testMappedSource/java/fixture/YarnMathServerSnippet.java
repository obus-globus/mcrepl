package fixture;

import java.util.Map;
import net.minecraft.util.math.MathHelper;

/** Cross-release Yarn class-name remap smoke for early Fabric releases. */
public final class YarnMathServerSnippet {
    private YarnMathServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = MathHelper.floor(3.75D);
        if (floor != 3) throw new AssertionError("unexpected MathHelper.floor result: " + floor);
        return "yarn;floor=" + floor + ";mode=" + context.get("executionMode");
    }
}
