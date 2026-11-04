package fixture;

import dev.mcrepl.api.ReplTarget;

@ReplTarget(
    versions = "1.7.10",
    loaders = "vanilla",
    sides = "server",
    defaultMapping = "mcp")
public final class UniversalSmokeRepl {
    private UniversalSmokeRepl() {}

    public static String run() {
        return SmokeHelper.value();
    }
}
