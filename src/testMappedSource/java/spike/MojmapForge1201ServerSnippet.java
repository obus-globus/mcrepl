package spike;

import java.util.Map;
import net.minecraft.util.Mth;

/** Compiled against Mojmap and remapped into the Forge 1.20.1 official/SRG runtime. */
public final class MojmapForge1201ServerSnippet {
    private MojmapForge1201ServerSnippet() {}

    public static Object run(Map<String, Object> context) {
        int floor = Mth.floor(3.75D);
        return "mojmap;floor=" + floor
            + ";mode=" + context.get("executionMode");
    }
}
