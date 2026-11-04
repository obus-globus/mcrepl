package fixture;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import dev.mcrepl.universal.fixture.LateMixinTarget;
import java.util.Map;

/** Proves that staged Mixins never publish when the managed run entrypoint fails. */
public final class FailingLateMixinSnippet {
    private FailingLateMixinSnippet() {}

    @Mixin(LateMixinTarget.class)
    static final class PulseMixin {
        @Inject(method = "pulse", at = @At("TAIL"))
        static void afterPulse(LateMixinTarget self, int value) {
            System.setProperty("mcrepl.fixture.failed-mixin-published", "true");
        }
    }

    public static Object run(Map<String, Object> context) throws Exception {
        Mixins.install(context, PulseMixin.class);
        throw new IllegalStateException("intentional lifecycle rollback failure");
    }
}
