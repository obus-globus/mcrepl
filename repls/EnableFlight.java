import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.SourceMapping;
import dev.mcrepl.api.Ver;
import net.minecraft.client.Minecraft;

/**
 * Grants the local player permission to start flying without sending an abilities packet.
 * Run this on the client main thread. A later server abilities update may revoke the permission.
 */
@ReplTarget(
    versions = "[1.7.10,26.2]",
    loaders = "*",
    sides = "client",
    defaultMapping = "mcp")
// Official names exist for every catalogued loader target from 1.14.4 onward.
@SourceMapping(value = "mojmap", versions = "[1.14.4,26.2]")
// Feather is portable across Vanilla and every loader available in this old release era.
@SourceMapping(value = "feather", versions = "[1.8.1,1.14.3]")
public final class EnableFlight {
    private EnableFlight() {}

    public static String run() {
        if (!enableFlight()) {
            return "No client player is currently available";
        }
        return "Client flight enabled until the next server ability sync";
    }

    @Ver(versions = "[1.7.10,1.8]")
    private static boolean enableFlight$mcpEarly() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) return false;
        minecraft.thePlayer.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.8.1,1.14.3]")
    private static boolean enableFlight$featherClassic() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "[1.14.4,1.16.5]")
    private static boolean enableFlight$mojmapClassic() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.mayfly = true;
        return true;
    }

    @Ver(versions = "[1.17,26.2]")
    private static boolean enableFlight$mojmapModern() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.getAbilities().mayfly = true;
        return true;
    }
}
