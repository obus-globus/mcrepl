package spike;

import java.util.Map;
import net.minecraft.util.Mth;

/** Compiled and executed directly in the named Forge 26.2 Mojmap runtime. */
public final class MojmapForge262ServerSnippet {
    private MojmapForge262ServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = Mth.floor(3.75D);
        return "mojmap;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
