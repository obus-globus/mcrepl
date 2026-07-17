package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.Bootstrap;

/**
 * Experimental union shim. The net.minecraftforge annotation deliberately carries both the
 * legacy modid member and the modern value member; incompatible members are expected to be
 * ignored by the target generation's scanner and are the central Gate A test.
 */
@cpw.mods.fml.common.Mod(modid = "mcrepl", name = "mcREPL", version = "0.2.0")
@net.minecraftforge.fml.common.Mod(
    modid = "mcrepl",
    value = "mcrepl",
    name = "mcREPL",
    version = "0.2.0")
public final class ForgeEntrypoint {
    public ForgeEntrypoint() {
        Bootstrap.activate("forge-mod", null, null);
        ForgeTickHooks.install();
    }
}
