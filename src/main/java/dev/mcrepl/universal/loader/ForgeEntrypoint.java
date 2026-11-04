package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.Bootstrap;

/**
 * Union shim. The net.minecraftforge annotation deliberately carries both the
 * legacy modid member and the modern value member; incompatible members are expected to be
 * ignored by the target generation's scanner and are the central loader-compatibility test.
 */
@cpw.mods.fml.common.Mod(modid = "mcrepl", name = "mcREPL", version = Bootstrap.VERSION)
@net.minecraftforge.fml.common.Mod(
    modid = "mcrepl",
    value = "mcrepl",
    name = "mcREPL",
    version = Bootstrap.VERSION)
public final class ForgeEntrypoint {
    public ForgeEntrypoint() {
        ClassLoader loader = ForgeEntrypoint.class.getClassLoader();
        String mode = loader.getResource("neoforged_logo.png") == null
            ? "forge-mod" : "neoforge-mod";
        Bootstrap.activateFromLoader(mode);
        ForgeTickHooks.install();
    }
}
