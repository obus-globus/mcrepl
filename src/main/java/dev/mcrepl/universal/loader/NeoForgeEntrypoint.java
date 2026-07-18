package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.Bootstrap;

/** NeoForge javafml entrypoint; agent and premain activation remain loader-independent. */
@net.neoforged.fml.common.Mod("mcrepl")
public final class NeoForgeEntrypoint {
    public NeoForgeEntrypoint() {
        Bootstrap.activate("neoforge-mod", null, null);
        NeoForgeTickHooks.install();
    }
}
