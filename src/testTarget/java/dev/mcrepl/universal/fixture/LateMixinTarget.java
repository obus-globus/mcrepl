package dev.mcrepl.universal.fixture;

/** Repeatedly invoked fixture whose method body is retransformed by the post-load Mixin test. */
public final class LateMixinTarget {
    private volatile int pulses;

    public void pulse(int value) {
        pulses += value;
    }

    public int pulses() {
        return pulses;
    }
}
