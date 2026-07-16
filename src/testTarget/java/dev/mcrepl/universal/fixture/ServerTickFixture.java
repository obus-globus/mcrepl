package dev.mcrepl.universal.fixture;

import java.util.function.BooleanSupplier;

/** Shape-compatible miniature target for the Gate D transformer regression. */
public class ServerTickFixture {
    protected void tickServer(BooleanSupplier hasTime) {
        // The fixture preserves the real descriptor; its body is intentionally irrelevant.
    }

    public void invokeTick() {
        tickServer(null);
    }
}
