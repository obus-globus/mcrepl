package dev.mcrepl.universal.fixture;

/** Shape-compatible miniature client target for the tick-hook transformer regression. */
public class ClientTickFixture {
    private void tick() {
        // The fixture preserves the real descriptor; its body is intentionally irrelevant.
    }

    public void invokeTick() {
        tick();
    }
}
