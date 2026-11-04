package fixture;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import dev.mcrepl.universal.fixture.LateMixinTarget;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Instance-attached source proving cross-loader dispatch and reversible TAIL injection. */
public final class LateMixinSnippet {
    private static final AtomicInteger CALLS = new AtomicInteger();

    private LateMixinSnippet() {}

    @Mixin(LateMixinTarget.class)
    static final class PulseMixin {
        @Inject(method = "pulse", at = @At("TAIL"))
        static void afterPulse(LateMixinTarget self, int value) {
            CALLS.addAndGet(value);
            System.setProperty("mcrepl.fixture.mixin.calls", Integer.toString(CALLS.get()));
        }
    }

    public static Object run(Map<String, Object> context) throws Exception {
        Object result = Mixins.install(context, PulseMixin.class);
        int before = Integer.parseInt(System.getProperty("mcrepl.fixture.mixin.calls", "0"));
        Thread.sleep(150L);
        int after = Integer.parseInt(System.getProperty("mcrepl.fixture.mixin.calls", "0"));
        return result + ";callsBefore=" + before + ";callsAfter=" + after;
    }

    public static Object fail(Map<String, Object> context) throws Exception {
        Mixins.install(context, PulseMixin.class);
        throw new IllegalStateException("intentional lifecycle rollback failure");
    }

    public static Object uninstall(Map<String, Object> context) {
        int cleanups = Integer.parseInt(
            System.getProperty("mcrepl.fixture.mixin.cleanups", "0")) + 1;
        System.setProperty("mcrepl.fixture.mixin.cleanups", Integer.toString(cleanups));
        return "cleanup=" + cleanups + ";mode=" + context.get("executionMode");
    }
}
