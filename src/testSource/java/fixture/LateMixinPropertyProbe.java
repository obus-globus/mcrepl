package fixture;

import java.util.Map;

/** One-shot probe for the process-wide live-Mixin fixture counter. */
public final class LateMixinPropertyProbe {
    private LateMixinPropertyProbe() {}

    public static Object run(Map<String, Object> context) {
        return System.getProperty("mcrepl.fixture.mixin.calls", "0");
    }
}
