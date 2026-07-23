package dev.mcrepl.universal;

/** Loaded child-first by the call-site lifetime fixture; never reference this class directly. */
public final class DisposableLateMixinHandler {
    private DisposableLateMixinHandler() {}

    public static void accept(String value) {
        System.setProperty("mcrepl.fixture.mutable-call-site", value);
    }
}
