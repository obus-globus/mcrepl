package spike;

import dev.mcrepl.api.ReplTarget;
import net.minecraft.client.MinecraftClient;

/** Focused regression source for the Yarn -> Intermediary -> Vanilla mapping route. */
@ReplTarget(
    versions = "[1.14,1.14.1]",
    loaders = "vanilla",
    sides = "client",
    defaultMapping = "yarn")
public final class YarnVanilla114Repl {
    private YarnVanilla114Repl() {}

    public static boolean run() {
        MinecraftClient minecraft = MinecraftClient.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.allowFlying = true;
        return true;
    }
}
