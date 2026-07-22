package spike;

import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.SourceMapping;
import dev.mcrepl.api.Ver;
import net.minecraft.util.Mth;
import net.minecraft.util.math.MathHelper;

@ReplTarget(
    versions = "[1.14.3,1.14.4]",
    loaders = "vanilla",
    sides = "server",
    defaultMapping = "mojmap")
@SourceMapping(value = "mcp", versions = "[,1.14.3]")
public final class UniversalApiBoundaryRepl {
    private UniversalApiBoundaryRepl() {}

    public static int run() {
        return floor();
    }

    @Ver("[,1.14.3]")
    private static int floor$mcp() {
        return MathHelper.floor(1.75D);
    }

    @Ver("[1.14.4,]")
    private static int floor$mojmap() {
        return Mth.floor(1.75D);
    }
}
