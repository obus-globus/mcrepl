package fixture;

import java.util.Map;

/** One-shot proof that a failed run never published its staged Mixin. */
public final class FailedLateMixinPropertyProbe {
    private FailedLateMixinPropertyProbe() {}

    public static Object run(Map<String, Object> context) {
        return System.getProperty("mcrepl.fixture.failed-mixin-published", "false");
    }
}
