package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.Bootstrap;
import net.fabricmc.api.ModInitializer;

/** Thin Fabric/Legacy Fabric discovery shim. */
public final class FabricEntrypoint implements ModInitializer {
    @Override
    public void onInitialize() {
        Bootstrap.activate("fabric-mod", null, null);
    }
}

