package spike;

import dev.mcrepl.api.ReplTarget;

@ReplTarget(
    versions = "1.7.10",
    loaders = "legacy-fabric",
    sides = "server",
    defaultMapping = "mcp")
public final class UniversalCrossLoaderSmokeRepl {
    private UniversalCrossLoaderSmokeRepl() {}

    public static String run() {
        return "universal-mcp-on-legacy-fabric";
    }
}
